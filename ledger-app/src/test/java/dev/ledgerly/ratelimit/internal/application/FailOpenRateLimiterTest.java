package dev.ledgerly.ratelimit.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class FailOpenRateLimiterTest {

    private static final Quota QUOTA = new Quota(60, Duration.ofMinutes(1), 10);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FlakyStore store = new FlakyStore();
    private final CircuitBreaker breaker =
            FailOpenRateLimiter.circuitBreaker(new CircuitBreakerSettings(50, 4, 4, Duration.ofMillis(200), 2));
    private final FailOpenRateLimiter limiter = new FailOpenRateLimiter(store, breaker, registry);

    @Test
    void passesTheStoresDecisionOn() {
        Optional<Decision> decision = limiter.take("user:a", QUOTA);

        assertThat(decision)
                .hasValueSatisfying(taken -> assertThat(taken.allowed()).isTrue());
        assertThat(bypassed("error") + bypassed("timeout") + bypassed("circuit_open"))
                .isZero();
    }

    @Test
    void aStoreThatTimesOutLetsTheRequestThroughAndIsCounted() {
        store.failWith(new RateLimitStore.TimedOut(new RuntimeException("no answer in 200 ms")));

        assertThat(limiter.take("user:a", QUOTA)).isEmpty();
        assertThat(bypassed("timeout")).isEqualTo(1);
    }

    @Test
    void aStoreThatFailsLetsTheRequestThroughAndIsCounted() {
        store.failWith(new IllegalStateException("connection refused"));

        assertThat(limiter.take("user:a", QUOTA)).isEmpty();
        assertThat(bypassed("error")).isEqualTo(1);
    }

    @Test
    void afterEnoughFailuresTheStoreIsNotAskedAtAll() {
        store.failWith(new RateLimitStore.TimedOut(new RuntimeException("no answer in 200 ms")));
        for (int i = 0; i < 4; i++) {
            limiter.take("user:a", QUOTA);
        }
        int callsWhenOpened = store.calls.get();

        for (int i = 0; i < 100; i++) {
            assertThat(limiter.take("user:a", QUOTA)).isEmpty();
        }

        assertThat(store.calls.get()).isEqualTo(callsWhenOpened);
        assertThat(bypassed("circuit_open")).isEqualTo(100);
        assertThat(circuitState()).isEqualTo(2);
    }

    @Test
    void closesAgainOnceTheStoreAnswers() throws InterruptedException {
        store.failWith(new IllegalStateException("connection refused"));
        for (int i = 0; i < 4; i++) {
            limiter.take("user:a", QUOTA);
        }
        assertThat(circuitState()).isEqualTo(2);

        store.recover();
        Thread.sleep(250);
        // Half open: two trial calls, both answered.
        assertThat(limiter.take("user:a", QUOTA)).isPresent();
        assertThat(circuitState()).isEqualTo(1);
        assertThat(limiter.take("user:a", QUOTA)).isPresent();

        assertThat(circuitState()).isZero();
        assertThat(limiter.take("user:a", QUOTA)).isPresent();
    }

    private double bypassed(String reason) {
        var counter = registry.find("ledgerly.ratelimit.bypassed")
                .tag("reason", reason)
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private double circuitState() {
        return registry.get("ledgerly.ratelimit.circuit.state").gauge().value();
    }

    /** A store that answers like an empty bucket of the in-memory kind, or fails as told. */
    private static final class FlakyStore implements RateLimitStore {

        final AtomicInteger calls = new AtomicInteger();
        private final InMemoryRateLimitStore answers = new InMemoryRateLimitStore(() -> 0L);
        private volatile @Nullable RuntimeException failure;

        void failWith(RuntimeException failure) {
            this.failure = failure;
        }

        void recover() {
            this.failure = null;
        }

        @Override
        public Decision take(String key, Quota quota) {
            calls.incrementAndGet();
            RuntimeException current = failure;
            if (current != null) {
                throw current;
            }
            return answers.take(key, quota);
        }
    }
}
