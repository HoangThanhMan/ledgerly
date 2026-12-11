package dev.ledgerly.payments;

import static dev.ledgerly.wallet.WalletApiDriver.body;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.idempotency.internal.application.FaultInjector;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.ledger.InvariantChecker;
import dev.ledgerly.wallet.WalletApiDriver;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** A payment request that dies after holding the money but before its key is completed holds nothing. */
class PaymentCrashRecoveryIT extends AbstractIntegrationTest {

    /** Fails the request of a given key once, inside its transaction, after the payment was written. */
    static final class FailOnce implements FaultInjector {

        private final Set<String> keys = ConcurrentHashMap.newKeySet();

        @Override
        public void beforeComplete(String key) {
            if (keys.remove(key)) {
                throw new IllegalStateException("failed before completing key " + key);
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FaultConfiguration {

        @Bean
        FailOnce failOnce() {
            return new FailOnce();
        }
    }

    private final RestTestClient client;
    private final FailOnce faults;
    private final JdbcClient jdbc;

    PaymentCrashRecoveryIT(@Autowired RestTestClient client, @Autowired FailOnce faults, @Autowired JdbcClient jdbc) {
        this.client = client;
        this.faults = faults;
        this.jdbc = jdbc;
    }

    @Test
    void retryAfterAFailureBetweenHoldAndKeyGetsExactlyOnePayment() {
        SignedUp customer = AuthDriver.signUp(client);
        RestTestClient asCustomer = AuthDriver.withToken(client, customer.token());
        UUID wallet = new WalletApiDriver(asCustomer).openWalletWith(1_000_000);
        UUID merchant = MerchantDriver.create(client, AuthDriver.register(client), "Fragile Shop");
        String key = UUID.randomUUID().toString();
        faults.keys.add(customer.userId() + ":" + key);

        WalletApiDriver.expectProblem(
                pay(asCustomer, key, merchant, wallet), HttpStatus.INTERNAL_SERVER_ERROR, "internal-error");
        assertThat(paymentsFrom(wallet)).isZero();
        assertThat(heldBy(wallet)).isZero();

        Map<String, Object> payment =
                body(pay(asCustomer, key, merchant, wallet).expectStatus().isAccepted());

        assertThat(paymentsFrom(wallet)).isOne();
        assertThat(heldBy(wallet)).isEqualTo(150_000);
        UUID id = UUID.fromString((String) requireNonNull(payment.get("id")));
        assertThat(body(pay(asCustomer, key, merchant, wallet).expectStatus().isAccepted()))
                .containsEntry("id", id.toString());
        assertThat(new InvariantChecker(jdbc).violations()).isEmpty();
    }

    private static RestTestClient.ResponseSpec pay(RestTestClient as, String key, UUID merchant, UUID wallet) {
        return as.post()
                .uri("/v1/payments")
                .header(WalletApiDriver.IDEMPOTENCY_KEY, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("merchantId", merchant, "walletId", wallet, "amount", "150000", "currency", "VND"))
                .exchange();
    }

    private long paymentsFrom(UUID wallet) {
        return jdbc.sql("SELECT count(*) FROM payments WHERE wallet_id = :wallet")
                .param("wallet", wallet)
                .query(Long.class)
                .single();
    }

    private long heldBy(UUID wallet) {
        return jdbc.sql("SELECT held FROM accounts WHERE id = :wallet")
                .param("wallet", wallet)
                .query(Long.class)
                .single();
    }
}
