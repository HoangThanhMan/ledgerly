package dev.ledgerly.payments;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static dev.ledgerly.wallet.WalletApiDriver.expectProblem;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.payments.internal.application.PaymentJobs;
import dev.ledgerly.wallet.WalletApiDriver;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Deciding or refunding a payment must not wait forever for the payment's row. Another session holds the lock on it
 * here, the way a slow or stuck transaction would.
 */
class PaymentLockTimeoutIT extends AbstractIntegrationTest {

    /** Over the free plan's limit of 2,000,000 VND: screening sends it to review. */
    private static final long REVIEWED_AMOUNT = 3_000_000;

    private final RestTestClient client;
    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final PaymentJobs jobs;
    private final RestTestClient asCustomer;
    private final WalletApiDriver wallets;
    private final UUID merchant;
    private final RestTestClient asMerchant;

    PaymentLockTimeoutIT(
            @Autowired RestTestClient client,
            @Autowired DataSource dataSource,
            @Autowired JdbcClient jdbc,
            @Autowired PaymentJobs jobs) {
        this.client = client;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.jobs = jobs;
        this.asCustomer = AuthDriver.signedIn(client);
        this.wallets = new WalletApiDriver(asCustomer);
        String owner = AuthDriver.register(client);
        this.merchant = MerchantDriver.create(client, owner, "Locked Shop");
        this.asMerchant = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner, merchant));
    }

    @Test
    void refundOfAPaymentThatStaysLockedIsRejectedAsOverloadedAndCanBeRetried() throws Exception {
        UUID wallet = wallets.openWalletWith(1_000_000);
        UUID payment = pay(wallet, 150_000);
        jobs.screenPending();
        String key = UUID.randomUUID().toString();

        try (Connection holder = lockedPayment(payment)) {
            Timed<RestTestClient.ResponseSpec> refund = timed(() -> refund(payment, key, 50_000));

            expectProblem(refund.result(), HttpStatus.SERVICE_UNAVAILABLE, "overloaded");
            refund.result().expectHeader().valueEquals("Retry-After", "1");
            assertThat(refund.took()).isBetween(Duration.ofMillis(1_900), Duration.ofSeconds(5));
            holder.rollback();
        }

        assertThat(paymentAs(asCustomer, payment)).containsEntry("refundedAmount", "0");
        // Nothing was stored under the key: the retry refunds.
        refund(payment, key, 50_000).expectStatus().isCreated();
        assertThat(paymentAs(asCustomer, payment)).containsEntry("refundedAmount", "50000");
    }

    @Test
    void reviewOfAPaymentThatStaysLockedIsRejectedAsOverloaded() throws Exception {
        UUID payment = pay(wallets.openWalletWith(5_000_000), REVIEWED_AMOUNT);
        jobs.screenPending();
        RestTestClient asOps = operator();

        try (Connection holder = lockedPayment(payment)) {
            Timed<RestTestClient.ResponseSpec> review = timed(() -> review(asOps, payment));

            expectProblem(review.result(), HttpStatus.SERVICE_UNAVAILABLE, "overloaded");
            assertThat(review.took()).isBetween(Duration.ofMillis(1_900), Duration.ofSeconds(5));
            holder.rollback();
        }

        assertThat(paymentAs(asCustomer, payment)).containsEntry("status", "IN_REVIEW");
        review(asOps, payment).expectStatus().isOk();
        assertThat(paymentAs(asCustomer, payment)).containsEntry("status", "CAPTURED");
    }

    /** The worker passes over the locked payment without waiting for it, and decides it in a later round. */
    @Test
    void screeningSkipsAPaymentThatStaysLocked() throws Exception {
        // Other tests leave payments waiting. Screen them first, so this one is in the next batch.
        while (jobs.screenPending() > 0) {}
        UUID payment = pay(wallets.openWalletWith(1_000_000), 10_000);

        try (Connection holder = lockedPayment(payment)) {
            Timed<Integer> screening = timed(jobs::screenPending);

            // Less than the lock timeout: the worker did not wait for the lock at all.
            assertThat(screening.took()).isLessThan(Duration.ofSeconds(1));
            assertThat(paymentAs(asCustomer, payment)).containsEntry("status", "PENDING_RISK");
            holder.rollback();
        }

        jobs.screenPending();
        assertThat(paymentAs(asCustomer, payment)).containsEntry("status", "CAPTURED");
    }

    record Timed<T>(T result, Duration took) {}

    /** On another thread with a deadline: if the lock wait were unbounded, the call would never return. */
    private static <T> Timed<T> timed(Supplier<T> call) throws Exception {
        long started = System.nanoTime();
        T result = CompletableFuture.supplyAsync(call).get(10, TimeUnit.SECONDS);
        return new Timed<>(result, Duration.ofNanos(System.nanoTime() - started));
    }

    /** A connection in a transaction that holds the lock on the payment's row until it ends. */
    private Connection lockedPayment(UUID payment) throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement statement =
                connection.prepareStatement("SELECT 1 FROM payments WHERE id = ? FOR NO KEY UPDATE")) {
            statement.setObject(1, payment);
            statement.execute();
        }
        return connection;
    }

    private RestTestClient operator() {
        SignedUp ops = AuthDriver.signUp(client);
        MerchantDriver.makeOps(jdbc, ops.userId());
        return AuthDriver.withToken(client, AuthDriver.login(client, ops.email()));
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

    private RestTestClient.ResponseSpec refund(UUID payment, String key, long amount) {
        return asMerchant
                .post()
                .uri("/v1/payments/{id}/refunds", payment)
                .header(WalletApiDriver.IDEMPOTENCY_KEY, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amount", Long.toString(amount), "currency", "VND"))
                .exchange();
    }

    private static RestTestClient.ResponseSpec review(RestTestClient as, UUID payment) {
        return as.post()
                .uri("/v1/payments/{id}/review", payment)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("decision", "APPROVE"))
                .exchange();
    }

    private static Map<String, Object> paymentAs(RestTestClient as, UUID payment) {
        return body(as.get()
                .uri("/v1/payments/{id}", payment)
                .exchange()
                .expectStatus()
                .isOk());
    }
}
