package dev.ledgerly.ratelimit;

import static dev.ledgerly.wallet.WalletApiDriver.IDEMPOTENT_REPLAYED;
import static dev.ledgerly.wallet.WalletApiDriver.body;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.TestcontainersConfiguration;
import dev.ledgerly.identity.AuthDriver;
import dev.ledgerly.identity.AuthDriver.SignedUp;
import dev.ledgerly.identity.MerchantDriver;
import dev.ledgerly.wallet.WalletApiDriver;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * The limits as a client meets them: whose bucket a request takes from, what a refusal looks like, and that a refusal
 * leaves no trace. Low quotas of their own, so the context is not shared with the other tests.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "ledgerly.outbox.relay.enabled=false",
            "ledgerly.payments.jobs.enabled=false",
            "spring.kafka.listener.auto-startup=false",
            "ledgerly.security.password.bcrypt-strength=4",
            // A token every 250 ms, 8 at once: enough to sign up and open two wallets.
            "ledgerly.ratelimit.users.limit=4",
            "ledgerly.ratelimit.users.per=1s",
            "ledgerly.ratelimit.users.burst=8",
            "ledgerly.ratelimit.plans.free.limit=3",
            "ledgerly.ratelimit.plans.free.per=1m",
            "ledgerly.ratelimit.plans.free.burst=3",
            "ledgerly.ratelimit.plans.pro.limit=60",
            "ledgerly.ratelimit.plans.pro.per=1m",
            "ledgerly.ratelimit.plans.pro.burst=6",
            "ledgerly.ratelimit.plan-cache-ttl=0s",
            "ledgerly.ratelimit.circuit-breaker.open-for=1s"
        })
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RateLimitIT {

    @Autowired
    RestTestClient client;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MeterRegistry registry;

    @Test
    void aUserOverTheQuotaIsRefusedWithProblemDetails() {
        RestTestClient user = AuthDriver.signedIn(client);

        EntityExchangeResult<String> refused = untilRefused(user, "/v1/wallets");

        HttpHeaders headers = refused.getResponseHeaders();
        assertThat(headers.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(Long.parseLong(requireNonNull(headers.getFirst(HttpHeaders.RETRY_AFTER))))
                .isEqualTo(1);
        assertThat(headers.getFirst("RateLimit-Limit")).isEqualTo("8");
        assertThat(headers.getFirst("RateLimit-Remaining")).isEqualTo("0");
        // Under 8 tokens at 4 a second: full again in 2 s, rounded up.
        assertThat(headers.getFirst("RateLimit-Reset")).isEqualTo("2");
        assertThat(refused.getResponseBody())
                .contains("\"type\":\"/problems/rate-limited\"")
                .contains("\"status\":429")
                .contains("\"instance\":\"/v1/wallets\"")
                .contains("this user");
    }

    @Test
    void eachUserHasABucketOfTheirOwn() {
        RestTestClient first = AuthDriver.signedIn(client);
        RestTestClient second = AuthDriver.signedIn(client);

        untilRefused(first, "/v1/wallets");

        // One token taken of 8: the filter runs once per request.
        second.get()
                .uri("/v1/wallets")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals("RateLimit-Remaining", "7");
    }

    @Test
    void allApiKeysOfAMerchantShareItsQuota() {
        SignedUp owner = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        RestTestClient asOwner = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner.token(), shop));
        RestTestClient firstKey = withKey(createKey(asOwner, shop));
        RestTestClient secondKey = withKey(createKey(asOwner, shop));

        // FREE: 3 at once, then one every 20 s.
        firstKey.get().uri("/v1/merchants/current").exchange().expectStatus().isOk();
        secondKey.get().uri("/v1/merchants/current").exchange().expectStatus().isOk();
        firstKey.get().uri("/v1/merchants/current").exchange().expectStatus().isOk();

        secondKey
                .get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isEqualTo(429)
                .expectHeader()
                .valueEquals("RateLimit-Limit", "3")
                .expectBody(String.class)
                .value(problem -> assertThat(problem).contains("this merchant", "3 requests per 1 min"));
        // The merchant's owner signs in as a user, with a bucket of their own.
        asOwner.get().uri("/v1/merchants/current").exchange().expectStatus().isOk();
    }

    @Test
    void aMerchantOnTheProPlanGetsTheProQuota() {
        SignedUp owner = AuthDriver.signUp(client);
        UUID shop = MerchantDriver.create(client, owner.token(), "Shop");
        RestTestClient asOwner = AuthDriver.withToken(client, MerchantDriver.actFor(client, owner.token(), shop));
        RestTestClient key = withKey(createKey(asOwner, shop));
        SignedUp operator = AuthDriver.signUp(client);
        MerchantDriver.makeOps(jdbc, operator.userId());
        AuthDriver.withToken(client, AuthDriver.login(client, operator.email()))
                .put()
                .uri("/v1/merchants/{id}/plan", shop)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("plan", "PRO"))
                .exchange()
                .expectStatus()
                .isOk();

        for (int i = 0; i < 6; i++) {
            key.get().uri("/v1/merchants/current").exchange().expectStatus().isOk();
        }
        key.get()
                .uri("/v1/merchants/current")
                .exchange()
                .expectStatus()
                .isEqualTo(429)
                .expectHeader()
                .valueEquals("RateLimit-Limit", "6");
    }

    /**
     * A refusal must not be stored under the request's Idempotency-Key: otherwise every retry with that key would get
     * the 429 again, for as long as the key is kept, however long the client waits.
     */
    @Test
    void aRefusedRequestDoesNotUseUpItsIdempotencyKey() throws InterruptedException {
        RestTestClient user = AuthDriver.signedIn(client);
        WalletApiDriver wallets = new WalletApiDriver(user);
        UUID source = wallets.openWalletWith(1_000);
        UUID target = wallets.openWallet();
        String key = UUID.randomUUID().toString();

        int status;
        do {
            untilRefused(user, "/v1/wallets");
            status = wallets.transfer(key, source, target, "100")
                    .returnResult(String.class)
                    .getStatus()
                    .value();
        } while (status != 429);
        Integer stored = jdbc.sql("SELECT count(*) FROM idempotency_keys WHERE idem_key LIKE :key")
                .param("key", "%" + key)
                .query(Integer.class)
                .single();
        assertThat(stored).isZero();

        Thread.sleep(300);

        wallets.transfer(key, source, target, "100")
                .expectStatus()
                .isCreated()
                .expectHeader()
                .doesNotExist(IDEMPOTENT_REPLAYED);
    }

    /** Runs last: the circuit it opens stays open for a second after Redis answers again. */
    @Test
    @Order(Integer.MAX_VALUE)
    void whileRedisHangsRequestsGoThroughAndTheApplicationStaysHealthy() {
        RestTestClient user = AuthDriver.signedIn(client);
        double before = bypassed();
        TestcontainersConfiguration.REDIS
                .getDockerClient()
                .pauseContainerCmd(TestcontainersConfiguration.REDIS.getContainerId())
                .exec();
        try {
            // Twice the burst, all answered: none was limited.
            for (int i = 0; i < 16; i++) {
                user.get().uri("/v1/wallets").exchange().expectStatus().isOk();
            }
            client.get()
                    .uri("/actuator/health")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectBody(String.class)
                    .value(health -> assertThat(health).contains("\"UP\"").doesNotContainIgnoringCase("redis"));
        } finally {
            TestcontainersConfiguration.REDIS
                    .getDockerClient()
                    .unpauseContainerCmd(TestcontainersConfiguration.REDIS.getContainerId())
                    .exec();
        }
        assertThat(bypassed() - before).isEqualTo(16);
    }

    private double bypassed() {
        return registry.find("ledgerly.ratelimit.bypassed").counters().stream()
                .mapToDouble(counter -> counter.count())
                .sum();
    }

    /** Sends GETs until one is refused, and returns that one. */
    private static EntityExchangeResult<String> untilRefused(RestTestClient as, String path) {
        for (int i = 0; i < 100; i++) {
            EntityExchangeResult<String> result = as.get().uri(path).exchange().returnResult(String.class);
            if (result.getStatus().value() == 429) {
                return result;
            }
        }
        throw new AssertionError("100 requests to " + path + " and none refused");
    }

    private static String createKey(RestTestClient asOwner, UUID merchant) {
        Map<String, Object> created = body(asOwner.post()
                .uri("/v1/merchants/{id}/api-keys", merchant)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "server", "scopes", List.of("payments:read")))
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
