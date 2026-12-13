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
import dev.ledgerly.payments.internal.application.PaymentJobs;
import dev.ledgerly.wallet.WalletApiDriver;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** The merchant gives money back on a captured payment, in parts, never more than was paid. */
class RefundApiIT extends AbstractIntegrationTest {

    private final RestTestClient client;
    private final JdbcClient jdbc;
    private final PaymentJobs jobs;
    private final InvariantChecker invariants;

    private final RestTestClient asCustomer;
    private final WalletApiDriver wallets;
    private final UUID merchant;
    private final RestTestClient asMerchant;

    RefundApiIT(@Autowired RestTestClient client, @Autowired JdbcClient jdbc, @Autowired PaymentJobs jobs) {
        this.client = client;
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.invariants = new InvariantChecker(jdbc);
        this.asCustomer = AuthDriver.signedIn(client);
        this.wallets = new WalletApiDriver(asCustomer);
        String owner = AuthDriver.register(client);
        this.merchant = MerchantDriver.create(client, owner, "Refunding Shop");
        this.asMerchant = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner, merchant));
    }

    @Test
    void capturedPaymentIsRefundedInPartsUpToItsAmount() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = capturedPayment(wallet, 150_000);

        Map<String, Object> refund =
                body(refund(asMerchant, payment, UUID.randomUUID().toString(), 50_000)
                        .expectStatus()
                        .isCreated());
        refund(asMerchant, payment, UUID.randomUUID().toString(), 100_000)
                .expectStatus()
                .isCreated();
        expectProblem(
                refund(asMerchant, payment, UUID.randomUUID().toString(), 1),
                HttpStatus.UNPROCESSABLE_CONTENT,
                "refund-exceeds-payment");

        assertThat(refund)
                .containsEntry("paymentId", payment.toString())
                .containsEntry("amount", "50000")
                .containsEntry("currency", "VND");
        assertThat(paymentAs(asCustomer, payment)).containsEntry("refundedAmount", "150000");
        assertThat(wallets.balanceOf(wallet)).isEqualTo("1000000");
        assertThat(invariants.violations()).isEmpty();
    }

    @Test
    void retryWithTheSameKeyRefundsOnce() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = capturedPayment(wallet, 150_000);
        String key = UUID.randomUUID().toString();

        Map<String, Object> first =
                body(refund(asMerchant, payment, key, 50_000).expectStatus().isCreated());
        RestTestClient.ResponseSpec retry = refund(asMerchant, payment, key, 50_000);

        retry.expectStatus().isCreated().expectHeader().valueEquals(WalletApiDriver.IDEMPOTENT_REPLAYED, "true");
        assertThat(body(retry)).containsEntry("id", first.get("id"));
        assertThat(paymentAs(asCustomer, payment)).containsEntry("refundedAmount", "50000");
        assertThat(wallets.balanceOf(wallet)).isEqualTo("900000");
    }

    @Test
    void apiKeyNeedsTheWriteScope() {
        UUID payment = capturedPayment(wallets.openWalletWith(1_000_000), 150_000);

        refund(
                        withKey(apiKey(List.of("payments:write"))),
                        payment,
                        UUID.randomUUID().toString(),
                        10_000)
                .expectStatus()
                .isCreated();
        expectProblem(
                refund(
                        withKey(apiKey(List.of("payments:read"))),
                        payment,
                        UUID.randomUUID().toString(),
                        10_000),
                HttpStatus.FORBIDDEN,
                "forbidden");
    }

    @Test
    void onlyTheMerchantAndOperatorsRefund() {
        UUID payment = capturedPayment(wallets.openWalletWith(1_000_000), 150_000);
        SignedUp ops = AuthDriver.signUp(client);
        MerchantDriver.makeOps(jdbc, ops.userId());
        RestTestClient asOps = AuthDriver.withToken(client, AuthDriver.login(client, ops.email()));

        expectProblem(
                refund(asCustomer, payment, UUID.randomUUID().toString(), 10_000), HttpStatus.FORBIDDEN, "forbidden");
        expectProblem(
                refund(AuthDriver.signedIn(client), payment, UUID.randomUUID().toString(), 10_000),
                HttpStatus.NOT_FOUND,
                "payment-not-found");
        refund(asOps, payment, UUID.randomUUID().toString(), 10_000)
                .expectStatus()
                .isCreated();
    }

    @Test
    void paymentThatWasNotCapturedCannotBeRefunded() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID inReview = pay(wallet, 3_000_000);
        jobs.screenPending();
        UUID pending = pay(wallet, 10_000);

        expectProblem(
                refund(asMerchant, inReview, UUID.randomUUID().toString(), 1),
                HttpStatus.CONFLICT,
                "payment-not-captured");
        expectProblem(
                refund(asMerchant, pending, UUID.randomUUID().toString(), 1),
                HttpStatus.CONFLICT,
                "payment-not-captured");
        assertThat(paymentAs(asCustomer, inReview)).containsEntry("refundedAmount", "0");
    }

    private UUID capturedPayment(UUID wallet, long amount) {
        UUID payment = pay(wallet, amount);
        jobs.screenPending();
        assertThat(paymentAs(asCustomer, payment)).containsEntry("status", "CAPTURED");
        return payment;
    }

    private UUID pay(UUID wallet, long amount) {
        Map<String, Object> payment = body(asCustomer
                .post()
                .uri("/v1/payments")
                .header(WalletApiDriver.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "merchantId", merchant, "walletId", wallet, "amount", Long.toString(amount), "currency", "VND"))
                .exchange()
                .expectStatus()
                .isAccepted());
        return UUID.fromString((String) requireNonNull(payment.get("id")));
    }

    private static RestTestClient.ResponseSpec refund(RestTestClient as, UUID payment, String key, long amount) {
        return as.post()
                .uri("/v1/payments/{id}/refunds", payment)
                .header(WalletApiDriver.IDEMPOTENCY_KEY, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", Long.toString(amount), "currency", "VND"))
                .exchange();
    }

    private static Map<String, Object> paymentAs(RestTestClient as, UUID payment) {
        return body(as.get()
                .uri("/v1/payments/{id}", payment)
                .exchange()
                .expectStatus()
                .isOk());
    }

    private String apiKey(List<String> scopes) {
        Map<String, Object> created = body(asMerchant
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
