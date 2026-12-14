package dev.ledgerly.ratelimit.internal.application;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Buckets in this instance's memory. Every api instance then has buckets of its own, so with N instances behind a
 * load balancer a merchant gets up to N times its quota. Only for measuring exactly that: the default store is Redis.
 *
 * <p>Buckets are never evicted: one entry per merchant and user seen since the start.
 */
public final class InMemoryRateLimitStore implements RateLimitStore {

    private final Map<String, TokenBucket.State> buckets = new ConcurrentHashMap<>();
    private final LongSupplier nowMicros;

    /**
     * A store on the given clock.
     *
     * @param nowMicros the current time in microseconds, from any fixed origin
     */
    public InMemoryRateLimitStore(LongSupplier nowMicros) {
        this.nowMicros = nowMicros;
    }

    /** A store on {@link System#nanoTime()}. */
    public static InMemoryRateLimitStore onSystemTime() {
        return new InMemoryRateLimitStore(() -> System.nanoTime() / 1_000);
    }

    @Override
    public Decision take(String key, Quota quota) {
        Decision[] decision = new Decision[1];
        buckets.compute(key, (ignored, state) -> {
            TokenBucket.Taken taken = TokenBucket.take(state, nowMicros.getAsLong(), quota);
            decision[0] = taken.decision();
            return taken.state();
        });
        return decision[0];
    }
}
