package dev.ledgerly.ratelimit.internal.application;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the store for a decision, and lets the request through when it cannot get one. A limit protects the
 * platform; a request is never refused because the store is down.
 *
 * <p>A store that hangs is worse than one that is down: every request would wait out the timeout. So a circuit
 * breaker counts the failures, and once too many of the last calls failed it stops asking: requests then go through
 * at once, without a call, until a few trial calls show the store answers again.
 *
 * <p>Every request let through without a decision is counted by {@code ledgerly.ratelimit.bypassed}, tagged with why:
 * {@code timeout}, {@code error} or {@code circuit_open}. {@code ledgerly.ratelimit.circuit.state} is 0 while the
 * circuit is closed, 1 while trial calls are made and 2 while it is open.
 */
public final class FailOpenRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(FailOpenRateLimiter.class);

    private final RateLimitStore store;
    private final CircuitBreaker breaker;
    private final Counter timeouts;
    private final Counter errors;
    private final Counter circuitOpen;

    public FailOpenRateLimiter(RateLimitStore store, CircuitBreaker breaker, MeterRegistry registry) {
        this.store = store;
        this.breaker = breaker;
        this.timeouts = bypassed(registry, "timeout");
        this.errors = bypassed(registry, "error");
        this.circuitOpen = bypassed(registry, "circuit_open");
        Gauge.builder("ledgerly.ratelimit.circuit.state", breaker, FailOpenRateLimiter::stateCode)
                .description("Circuit in front of the rate limit store: 0 closed, 1 trial calls, 2 open")
                .register(registry);
        breaker.getEventPublisher()
                .onStateTransition(event -> log.warn(
                        "Rate limit store circuit {}: requests are {}",
                        event.getStateTransition(),
                        event.getStateTransition().getToState() == CircuitBreaker.State.OPEN
                                ? "let through unlimited"
                                : "limited again"));
    }

    /** A circuit breaker with these settings. */
    public static CircuitBreaker circuitBreaker(CircuitBreakerSettings settings) {
        return CircuitBreaker.of(
                "ratelimit-store",
                CircuitBreakerConfig.custom()
                        .failureRateThreshold(settings.failureRatePercent())
                        .slidingWindowType(SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(settings.window())
                        .minimumNumberOfCalls(settings.minimumCalls())
                        .waitDurationInOpenState(settings.openFor())
                        .permittedNumberOfCallsInHalfOpenState(settings.trialCalls())
                        .build());
    }

    /** The store's decision, or empty if the request goes through without one. */
    public Optional<Decision> take(String key, Quota quota) {
        try {
            return Optional.of(breaker.executeSupplier(() -> store.take(key, quota)));
        } catch (CallNotPermittedException e) {
            circuitOpen.increment();
        } catch (RateLimitStore.TimedOut e) {
            timeouts.increment();
        } catch (RuntimeException e) {
            errors.increment();
            log.debug("Rate limit store failed", e);
        }
        return Optional.empty();
    }

    private static Counter bypassed(MeterRegistry registry, String reason) {
        return Counter.builder("ledgerly.ratelimit.bypassed")
                .description("Requests let through without a rate limit decision")
                .tag("reason", reason)
                .register(registry);
    }

    private static double stateCode(CircuitBreaker breaker) {
        return switch (breaker.getState()) {
            case CLOSED, DISABLED, METRICS_ONLY -> 0;
            case HALF_OPEN -> 1;
            case OPEN, FORCED_OPEN -> 2;
        };
    }
}
