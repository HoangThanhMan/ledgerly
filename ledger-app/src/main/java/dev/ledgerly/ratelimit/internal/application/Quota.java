package dev.ledgerly.ratelimit.internal.application;

import java.time.Duration;

/**
 * How many requests a merchant or a user may send: {@code limit} per {@code per} on average, and up to {@code burst}
 * at once. As a token bucket: it holds at most {@code burst} tokens, refills at {@code limit / per}, and every request
 * takes one token.
 */
public record Quota(long limit, Duration per, long burst) {

    public Quota {
        if (limit < 1 || burst < 1 || per.isNegative() || per.isZero()) {
            throw new IllegalArgumentException("A quota needs a positive limit, period and burst, not " + limit
                    + " per " + per + ", burst " + burst);
        }
    }

    /** Tokens added to the bucket every second. */
    public double tokensPerSecond() {
        return limit * 1_000_000_000.0 / per.toNanos();
    }

    /** The quota as a reader would put it, such as {@code 60 requests per 1 min}. */
    public String describe() {
        return limit + " requests per " + readable(per) + ", with bursts of up to " + burst;
    }

    private static String readable(Duration duration) {
        if (duration.toMillis() % 60_000 == 0) {
            return duration.toMinutes() + " min";
        }
        if (duration.toMillis() % 1_000 == 0) {
            return duration.toSeconds() + " s";
        }
        return duration.toMillis() + " ms";
    }
}
