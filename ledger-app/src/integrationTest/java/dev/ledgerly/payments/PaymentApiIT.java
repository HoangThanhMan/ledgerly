package dev.ledgerly.payments;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.ledger.InvariantChecker;
import dev.ledgerly.ledger.LedgerApi;
import dev.ledgerly.payments.internal.application.PaymentJobs;
import dev.ledgerly.wallet.WalletApiDriver;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Paying a merchant through the API: the money is held, then captured or given back, exactly once. */
class PaymentApiIT extends AbstractIntegrationTest {

    /** Below the free plan's limit of 2,000,000 VND: approved without review. */
    private static final long SMALL = 150_000;

    /** Above the free plan's limit: an operator decides. */
    private static final long LARGE = 3_000_000;

    private final RestTestClient client;
    private final JdbcClient jdbc;
    private final PaymentJobs jobs;
    private final LedgerApi ledger;
    private final InvariantChecker invariants;

    private final SignedUp customer;
    private final RestTestClient asCustomer;
    private final WalletApiDriver wallets;
    private final SignedUp owner;
    private final UUID merchant;

    PaymentApiIT(
            @Autowired RestTestClient client,
            @Autowired JdbcClient jdbc,
            @Autowired PaymentJobs jobs,
            @Autowired LedgerApi ledger) {
        this.client = client;
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.ledger = ledger;
        this.invariants = new InvariantChecker(jdbc);
        this.customer = AuthDriver.signUp(client);
        this.asCustomer = AuthDriver.withToken(client, customer.token());
        this.wallets = new WalletApiDriver(asCustomer);
        this.owner = AuthDriver.signUp(client);
        this.merchant = MerchantDriver.create(client, owner.token(), "Corner Shop");
    }

    @Test
    void paymentHoldsTheMoneyAndWaitsForItsDecision() {
        UUID wallet = wallets.openWalletWith(1_000_000);

        Map<String, Object> payment = body(pay(UUID.randomUUID().toString(), wallet, SMALL)
                .expectStatus()
                .isAccepted()
                .expectHeader()
                .valueMatches(HttpHeaders.LOCATION, "/v1/payments/[0-9a-f-]{36}"));

        assertThat(payment)
                .containsEntry("status", "PENDING_RISK")
                .containsEntry("amount", "150000")
                .containsEntry("refundedAmount", "0")
                .containsEntry("merchantReference", "order-1");
        Map<String, Object> walletBody = walletOf(wallet);
        assertThat(walletBody)
                .containsEntry("balance", "1000000")
                .containsEntry("held", "150000")
                .containsEntry("available", "850000");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void paymentWithinThePlanLimitIsCapturedForTheMerchant() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));

        assertThat(jobs.screenPending()).isPositive();

        assertThat(get(asCustomer, payment)).containsEntry("status", "CAPTURED").containsKey("decidedAt");
        assertThat(walletOf(wallet))
                .containsEntry("balance", "850000")
                .containsEntry("held", "0")
                .containsEntry("available", "850000");
        UUID clearing = ledger.clearingAccount(merchant, Currency.getInstance("VND"));
        assertThat(ledger.findAccount(clearing).orElseThrow().balance().amount())
                .isEqualTo(SMALL);
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void eachPaymentIsScreenedAgainstItsOwnMerchantsPlan() {
        UUID proMerchant = MerchantDriver.create(client, AuthDriver.register(client), "Big Shop");
        asOps().put()
                .uri("/v1/merchants/{id}/plan", proMerchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("plan", "PRO"))
                .exchange()
                .expectStatus()
                .isOk();
        UUID wallet = wallets.openWalletWith(10_000_000);
        UUID toFree = idOf(pay(UUID.randomUUID().toString(), merchant, wallet, LARGE));
        UUID toPro = idOf(pay(UUID.randomUUID().toString(), proMerchant, wallet, LARGE));

        jobs.screenPending();

        assertThat(get(asCustomer, toFree)).containsEntry("status", "IN_REVIEW");
        assertThat(get(asCustomer, toPro)).containsEntry("status", "CAPTURED");
    }

    @Test
    void paymentOverThePlanLimitWaitsForAnOperator() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, LARGE));
        jobs.screenPending();
        assertThat(get(asCustomer, payment)).containsEntry("status", "IN_REVIEW");

        review(asCustomer, payment, "APPROVE").expectStatus().isForbidden();
        Map<String, Object> approved =
                body(review(asOps(), payment, "APPROVE").expectStatus().isOk());

        assertThat(approved).containsEntry("status", "CAPTURED");
        assertThat(walletOf(wallet)).containsEntry("balance", "2000000").containsEntry("held", "0");
        review(asOps(), payment, "DECLINE").expectStatus().isEqualTo(409);
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void operatorDeclineGivesTheMoneyBack() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, LARGE));
        jobs.screenPending();

        Map<String, Object> declined =
                body(review(asOps(), payment, "DECLINE").expectStatus().isOk());

        assertThat(declined).containsEntry("status", "DECLINED").containsEntry("declineReason", "review-declined");
        assertThat(walletOf(wallet)).containsEntry("balance", "5000000").containsEntry("available", "5000000");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void paymentNotScreenedInTimeIsDeclined() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        jdbc.sql("UPDATE payments SET risk_deadline = now() - interval '1 second' WHERE id = :id")
                .param("id", payment)
                .update();

        assertThat(jobs.declineOverdue()).isPositive();

        assertThat(get(asCustomer, payment))
                .containsEntry("status", "DECLINED")
                .containsEntry("declineReason", "risk-timeout");
        assertThat(walletOf(wallet)).containsEntry("available", "1000000");
        jobs.screenPending();
        assertThat(get(asCustomer, payment))
                .as("a declined payment is never screened")
                .containsEntry("status", "DECLINED");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void reviewNobodyDidInTimeExpires() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, LARGE));
        jobs.screenPending();
        jdbc.sql("UPDATE payments SET review_deadline = now() - interval '1 second' WHERE id = :id")
                .param("id", payment)
                .update();

        jobs.declineOverdue();

        assertThat(get(asCustomer, payment))
                .containsEntry("status", "DECLINED")
                .containsEntry("declineReason", "review-expired");
        assertThat(walletOf(wallet)).containsEntry("available", "5000000");
    }

    /**
     * A worker that was down past the deadline screens the waiting payments when it comes back, often before the
     * sweeper runs. A payment past its deadline must still be declined: an undecided payment never goes through.
     */
    @Test
    void screeningAfterTheDeadlineDeclinesInsteadOfApproving() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        jdbc.sql("UPDATE payments SET risk_deadline = now() - interval '1 second' WHERE id = :id")
                .param("id", payment)
                .update();

        jobs.screenPending();

        assertThat(get(asCustomer, payment))
                .containsEntry("status", "DECLINED")
                .containsEntry("declineReason", "risk-timeout");
        assertThat(walletOf(wallet)).containsEntry("balance", "1000000").containsEntry("available", "1000000");
        assertThat(invariants.violations()).isEmpty();
    }

    /**
     * A payment that no decision can be applied to, here because its hold was closed behind its back, is first in
     * both queues. The jobs must log it and go on: the payments behind it are still decided.
     */
    @Test
    void aPaymentThatCannotBeDecidedDoesNotHoldUpTheOthers() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID broken = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        UUID late = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        UUID onTime = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        jdbc.sql("UPDATE holds SET status = 'RELEASED', closed_at = now() WHERE reference = :id")
                .param("id", broken)
                .update();
        jdbc.sql("UPDATE payments SET risk_deadline = now() - interval '1 hour' WHERE id = :id")
                .param("id", broken)
                .update();
        jdbc.sql("UPDATE payments SET risk_deadline = now() - interval '1 minute' WHERE id = :id")
                .param("id", late)
                .update();
        try {
            jobs.declineOverdue();
            jobs.screenPending();

            assertThat(get(asCustomer, late)).containsEntry("status", "DECLINED");
            assertThat(get(asCustomer, onTime)).containsEntry("status", "CAPTURED");
            assertThat(get(asCustomer, broken)).containsEntry("status", "PENDING_RISK");
        } finally {
            // Mend it, so the ledger is whole again for the other tests; the sweeper then declines it.
            jdbc.sql("UPDATE holds SET status = 'ACTIVE', closed_at = NULL WHERE reference = :id")
                    .param("id", broken)
                    .update();
            jobs.declineOverdue();
        }
    }

    @Test
    void operatorCannotApproveAReviewPastItsDeadline() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, LARGE));
        jobs.screenPending();
        jdbc.sql("UPDATE payments SET review_deadline = now() - interval '1 second' WHERE id = :id")
                .param("id", payment)
                .update();

        expectProblem(review(asOps(), payment, "APPROVE"), HttpStatus.CONFLICT, "payment-not-in-review");

        assertThat(get(asCustomer, payment))
                .containsEntry("status", "DECLINED")
                .containsEntry("declineReason", "review-expired");
        assertThat(walletOf(wallet)).containsEntry("balance", "5000000").containsEntry("available", "5000000");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void paymentBeyondWhatIsAvailableIsRefusedAndWritesNothing() {
        UUID wallet = wallets.openWalletWith(100_000);

        WalletApiDriver.expectProblem(
                pay(UUID.randomUUID().toString(), wallet, SMALL),
                HttpStatus.UNPROCESSABLE_CONTENT,
                "insufficient-funds");

        assertThat(walletOf(wallet)).containsEntry("held", "0");
        assertThat(paymentsFrom(wallet)).isZero();
    }

    @Test
    void retryWithTheSameKeyHoldsTheMoneyOnce() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        String key = UUID.randomUUID().toString();
        UUID first = idOf(pay(key, wallet, SMALL));

        RestTestClient.ResponseSpec retry = pay(key, wallet, SMALL);

        retry.expectStatus().isAccepted().expectHeader().valueEquals(WalletApiDriver.IDEMPOTENT_REPLAYED, "true");
        assertThat(idOf(retry)).isEqualTo(first);
        assertThat(walletOf(wallet)).containsEntry("held", "150000");
        assertThat(paymentsFrom(wallet)).isOne();
    }

    @Test
    void unknownMerchantAndSomeoneElsesWalletAreNotFound() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID strangersWallet = new WalletApiDriver(AuthDriver.signedIn(client)).openWalletWith(1_000_000);

        WalletApiDriver.expectProblem(
                pay(UUID.randomUUID().toString(), UUID.randomUUID(), wallet, SMALL),
                HttpStatus.NOT_FOUND,
                "merchant-not-found");
        WalletApiDriver.expectProblem(
                pay(UUID.randomUUID().toString(), merchant, strangersWallet, SMALL),
                HttpStatus.NOT_FOUND,
                "wallet-not-found");
    }

    @Test
    void onlyTheCustomerTheMerchantAndOperatorsSeeAPayment() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        String merchantToken = MerchantDriver.actFor(client, owner.token(), merchant);
        RestTestClient asOtherMerchant = AuthDriver.withToken(
                client,
                MerchantDriver.actFor(
                        client, owner.token(), MerchantDriver.create(client, owner.token(), "Other Shop")));

        assertThat(get(AuthDriver.withToken(client, merchantToken), payment)).containsEntry("id", payment.toString());
        assertThat(get(asOps(), payment)).containsEntry("id", payment.toString());
        assertThat(get(withKey(apiKey(merchantToken, List.of("payments:read"))), payment))
                .containsEntry("id", payment.toString());

        WalletApiDriver.expectProblem(
                getSpec(AuthDriver.signedIn(client), payment, ""), HttpStatus.NOT_FOUND, "payment-not-found");
        WalletApiDriver.expectProblem(getSpec(asOtherMerchant, payment, ""), HttpStatus.NOT_FOUND, "payment-not-found");
        WalletApiDriver.expectProblem(
                getSpec(withKey(apiKey(merchantToken, List.of("payments:write"))), payment, ""),
                HttpStatus.FORBIDDEN,
                "forbidden");
    }

    @Test
    void readingWithWaitReturnsAsSoonAsThePaymentIsDecided() throws Exception {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));
        CompletableFuture<Integer> screening = CompletableFuture.supplyAsync(
                jobs::screenPending, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));

        long start = System.nanoTime();
        Map<String, Object> decided =
                body(getSpec(asCustomer, payment, "?wait=5s").expectStatus().isOk());
        long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(decided).containsEntry("status", "CAPTURED");
        assertThat(waitedMillis).isBetween(200L, 4_000L);
        assertThat(screening.get(5, TimeUnit.SECONDS)).isPositive();
    }

    @Test
    void waitLongerThanFiveSecondsIsRefused() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = idOf(pay(UUID.randomUUID().toString(), wallet, SMALL));

        getSpec(asCustomer, payment, "?wait=6s").expectStatus().isBadRequest();
        getSpec(asCustomer, payment, "?wait=soon").expectStatus().isBadRequest();
    }

    private RestTestClient.ResponseSpec pay(String key, UUID wallet, long amount) {
        return pay(key, merchant, wallet, amount);
    }

    private RestTestClient.ResponseSpec pay(String key, UUID merchantId, UUID wallet, long amount) {
        return asCustomer
                .post()
                .uri("/v1/payments")
                .header(WalletApiDriver.IDEMPOTENCY_KEY, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "merchantId",
                        merchantId,
                        "walletId",
                        wallet,
                        "amount",
                        Long.toString(amount),
                        "currency",
                        "VND",
                        "merchantReference",
                        "order-1"))
                .exchange();
    }

    private static UUID idOf(RestTestClient.ResponseSpec response) {
        return UUID.fromString((String) requireNonNull(body(response).get("id")));
    }

    private static Map<String, Object> get(RestTestClient as, UUID payment) {
        return body(getSpec(as, payment, "").expectStatus().isOk());
    }

    private static RestTestClient.ResponseSpec getSpec(RestTestClient as, UUID payment, String query) {
        return as.get().uri("/v1/payments/" + payment + query).exchange();
    }

    private static RestTestClient.ResponseSpec review(RestTestClient as, UUID payment, String decision) {
        return as.post()
                .uri("/v1/payments/{id}/review", payment)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("decision", decision))
                .exchange();
    }

    private Map<String, Object> walletOf(UUID wallet) {
        return body(asCustomer
                .get()
                .uri("/v1/wallets/{id}", wallet)
                .exchange()
                .expectStatus()
                .isOk());
    }

    private long paymentsFrom(UUID wallet) {
        return jdbc.sql("SELECT count(*) FROM payments WHERE wallet_id = :wallet")
                .param("wallet", wallet)
                .query(Long.class)
                .single();
    }

    private RestTestClient asOps() {
        SignedUp ops = AuthDriver.signUp(client);
        MerchantDriver.makeOps(jdbc, ops.userId());
        return AuthDriver.withToken(client, AuthDriver.login(client, ops.email()));
    }

    private String apiKey(String merchantToken, List<String> scopes) {
        Map<String, Object> created = body(AuthDriver.withToken(client, merchantToken)
                .post()
                .uri("/v1/merchants/{id}/api-keys", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "server", "scopes", scopes))
                .exchange()
                .expectStatus()
                .isCreated());
        return (String) requireNonNull(created.get("key"));
    }

    private RestTestClient withKey(String key) {
        return client.mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "ApiKey " + key)
                .build();
    }
}
