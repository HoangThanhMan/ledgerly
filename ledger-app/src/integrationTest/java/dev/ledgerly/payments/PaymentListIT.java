package dev.ledgerly.payments;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static dev.ledgerly.wallet.WalletApiDriver.items;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.payments.internal.application.PaymentJobs;
import dev.ledgerly.wallet.WalletApiDriver;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** A merchant reads its payments page by page, and anyone who may see a payment reads its refunds. */
class PaymentListIT extends AbstractIntegrationTest {

    private static final ParameterizedTypeReference<List<Map<String, Object>>> JSON_ARRAY =
            new ParameterizedTypeReference<>() {};

    private final RestTestClient client;
    private final PaymentJobs jobs;

    private final RestTestClient asCustomer;
    private final WalletApiDriver wallets;
    private final UUID merchant;
    private final RestTestClient asMerchant;

    PaymentListIT(@Autowired RestTestClient client, @Autowired PaymentJobs jobs) {
        this.client = client;
        this.jobs = jobs;
        this.asCustomer = AuthDriver.signedIn(client);
        this.wallets = new WalletApiDriver(asCustomer);
        String owner = AuthDriver.register(client);
        this.merchant = MerchantDriver.create(client, owner, "Listing Shop");
        this.asMerchant = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner, merchant));
    }

    @Test
    void merchantPagesThroughItsOwnPaymentsNewestFirst() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID first = pay(merchant, wallet, 10_000);
        UUID second = pay(merchant, wallet, 20_000);
        UUID third = pay(merchant, wallet, 30_000);
        pay(otherMerchant(), wallet, 40_000);

        Map<String, Object> page1 = list(asMerchant, "?limit=2");
        Map<String, Object> page2 = list(asMerchant, "?limit=2&after=" + page1.get("nextCursor"));

        assertThat(ids(page1)).containsExactly(third, second);
        assertThat(page1.get("nextCursor")).isEqualTo(second.toString());
        assertThat(ids(page2)).containsExactly(first);
        assertThat(page2.get("nextCursor")).isNull();
        assertThat(items(page2).getFirst())
                .containsEntry("merchantId", merchant.toString())
                .containsEntry("amount", "10000");
    }

    @Test
    void statusKeepsOnlyThePaymentsInIt() {
        UUID wallet = wallets.openWalletWith(5_000_000);
        UUID inReview = pay(merchant, wallet, 3_000_000);
        UUID captured = pay(merchant, wallet, 10_000);
        jobs.screenPending();
        UUID pending = pay(merchant, wallet, 20_000);

        assertThat(ids(list(asMerchant, "?status=IN_REVIEW"))).containsExactly(inReview);
        assertThat(ids(list(asMerchant, "?status=CAPTURED"))).containsExactly(captured);
        assertThat(ids(list(asMerchant, "?status=PENDING_RISK"))).containsExactly(pending);
        assertThat(ids(list(asMerchant, ""))).containsExactly(pending, captured, inReview);
    }

    @Test
    void apiKeyNeedsTheReadScopeAndATokenMustActForAMerchant() {
        UUID payment = pay(merchant, wallets.openWalletWith(1_000_000), 10_000);

        assertThat(ids(list(withKey(apiKey(List.of("payments:read"))), ""))).containsExactly(payment);
        expectProblem(listing(withKey(apiKey(List.of("payments:write"))), ""), HttpStatus.FORBIDDEN, "forbidden");
        expectProblem(listing(asCustomer, ""), HttpStatus.FORBIDDEN, "forbidden");
        listing(client, "").expectStatus().isUnauthorized();
    }

    @Test
    void badPagingIsRefused() {
        expectProblem(listing(asMerchant, "?limit=0"), HttpStatus.BAD_REQUEST, "validation-error");
        expectProblem(listing(asMerchant, "?limit=101"), HttpStatus.BAD_REQUEST, "validation-error");
        listing(asMerchant, "?status=LOST").expectStatus().isBadRequest();
        listing(asMerchant, "?after=not-an-id").expectStatus().isBadRequest();
    }

    @Test
    void refundsAreListedOldestFirstToWhoeverMaySeeThePayment() {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = pay(merchant, wallet, 150_000);
        UUID untouched = pay(merchant, wallet, 10_000);
        jobs.screenPending();
        UUID firstRefund = refund(payment, 50_000);
        UUID secondRefund = refund(payment, 20_000);

        List<Map<String, Object>> refunds = refunds(asMerchant, payment);

        assertThat(refunds)
                .extracting(refund -> refund.get("id"))
                .containsExactly(firstRefund.toString(), secondRefund.toString());
        assertThat(refunds.getFirst())
                .containsEntry("paymentId", payment.toString())
                .containsEntry("amount", "50000")
                .containsEntry("currency", "VND");
        assertThat(refunds(asCustomer, payment)).hasSize(2);
        assertThat(refunds(withKey(apiKey(List.of("payments:read"))), payment)).hasSize(2);
        assertThat(refunds(asMerchant, untouched)).isEmpty();
        expectProblem(refundsOf(AuthDriver.signedIn(client), payment), HttpStatus.NOT_FOUND, "payment-not-found");
        expectProblem(
                refundsOf(withKey(apiKey(List.of("payments:write"))), payment), HttpStatus.FORBIDDEN, "forbidden");
        expectProblem(refundsOf(asMerchant, UUID.randomUUID()), HttpStatus.NOT_FOUND, "payment-not-found");
    }

    private static Map<String, Object> list(RestTestClient as, String query) {
        return body(listing(as, query).expectStatus().isOk());
    }

    private static RestTestClient.ResponseSpec listing(RestTestClient as, String query) {
        return as.get().uri("/v1/payments" + query).exchange();
    }

    private static List<UUID> ids(Map<String, Object> page) {
        return items(page).stream()
                .map(payment -> UUID.fromString((String) requireNonNull(payment.get("id"))))
                .toList();
    }

    private static List<Map<String, Object>> refunds(RestTestClient as, UUID payment) {
        return requireNonNull(refundsOf(as, payment)
                .expectStatus()
                .isOk()
                .expectBody(JSON_ARRAY)
                .returnResult()
                .getResponseBody());
    }

    private static RestTestClient.ResponseSpec refundsOf(RestTestClient as, UUID payment) {
        return as.get().uri("/v1/payments/{id}/refunds", payment).exchange();
    }

    private UUID otherMerchant() {
        return MerchantDriver.create(client, AuthDriver.register(client), "Other Shop");
    }

    private UUID pay(UUID to, UUID wallet, long amount) {
        Map<String, Object> payment = body(asCustomer
                .post()
                .uri("/v1/payments")
                .header(WalletApiDriver.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("merchantId", to, "walletId", wallet, "amount", Long.toString(amount), "currency", "VND"))
                .exchange()
                .expectStatus()
                .isAccepted());
        return UUID.fromString((String) requireNonNull(payment.get("id")));
    }

    private UUID refund(UUID payment, long amount) {
        Map<String, Object> refund = body(asMerchant
                .post()
                .uri("/v1/payments/{id}/refunds", payment)
                .header(WalletApiDriver.IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", Long.toString(amount), "currency", "VND"))
                .exchange()
                .expectStatus()
                .isCreated());
        return UUID.fromString((String) requireNonNull(refund.get("id")));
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
