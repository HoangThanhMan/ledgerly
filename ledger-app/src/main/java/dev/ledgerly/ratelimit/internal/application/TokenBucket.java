package dev.ledgerly.ratelimit.internal.application;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * The token bucket, as a function of its state and the time. {@link InMemoryRateLimitStore} uses it directly;
 * {@code ratelimit/token-bucket.lua} is the same algorithm, line for line, for Redis.
 *
 * <p>Unlike a counter that starts again at every whole minute, a bucket lets through at most its capacity plus what
 * refills meanwhile, in any window of time: never twice the limit across the turn of a minute.
 */
public final class TokenBucket {

    private static final double MICROS_PER_SECOND = 1_000_000.0;

    private TokenBucket() {}

    /** Tokens in the bucket (with fractions) at the time it was last looked at, in microseconds. */
    public record State(double tokens, long atMicros) {}

    /** The bucket after the request, and what the request was told. */
    public record Taken(State state, Decision decision) {}

    /**
     * Refills the bucket for the time since it was last looked at, then takes one token if there is a whole one.
     *
     * @param state the bucket as it was left, or null for a bucket never used (or expired): it starts full
     * @param nowMicros the current time in microseconds. A time before the bucket's own adds no tokens.
     */
    public static Taken take(@Nullable State state, long nowMicros, Quota quota) {
        double capacity = quota.burst();
        double rate = quota.tokensPerSecond();
        double tokens = state == null ? capacity : state.tokens();
        long at = state == null ? nowMicros : state.atMicros();
        if (nowMicros > at) {
            tokens = Math.min(capacity, tokens + (nowMicros - at) * rate / MICROS_PER_SECOND);
            at = nowMicros;
        }
        boolean allowed = tokens >= 1;
        long retryAfterMicros = 0;
        if (allowed) {
            tokens -= 1;
        } else {
            retryAfterMicros = (long) Math.ceil((1 - tokens) * MICROS_PER_SECOND / rate);
        }
        long untilFullMicros = (long) Math.ceil((capacity - tokens) * MICROS_PER_SECOND / rate);
        return new Taken(
                new State(tokens, at),
                new Decision(
                        allowed,
                        (long) Math.floor(tokens),
                        Duration.ofNanos(retryAfterMicros * 1_000),
                        Duration.ofNanos(untilFullMicros * 1_000)));
    }
}
