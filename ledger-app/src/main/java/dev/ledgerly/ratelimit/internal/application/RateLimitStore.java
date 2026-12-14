package dev.ledgerly.ratelimit.internal.application;

/** Keeps the buckets: takes a token from the bucket of {@code key}, as one atomic step. */
public interface RateLimitStore {

    /**
     * Takes a token from the bucket of {@code key}, filled and refilled by {@code quota}.
     *
     * @throws TimedOut if the store did not answer in time
     * @throws RuntimeException if the store failed in any other way
     */
    Decision take(String key, Quota quota);

    /** The store did not answer within its timeout. */
    final class TimedOut extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public TimedOut(Throwable cause) {
            super("The rate limit store did not answer in time", cause);
        }
    }
}
