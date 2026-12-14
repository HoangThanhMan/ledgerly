package dev.ledgerly.ratelimit.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.ratelimit.internal.application.TokenBucket.State;
import dev.ledgerly.ratelimit.internal.application.TokenBucket.Taken;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class TokenBucketTest {

    private static final long SECOND = 1_000_000L;

    /** 60 requests a minute, so one token a second, with bursts of up to 10. */
    private static final Quota SIXTY_A_MINUTE = new Quota(60, Duration.ofMinutes(1), 10);

    @Test
    void aNewBucketIsFullAndLetsExactlyItsBurstThrough() {
        List<Boolean> allowed = new ArrayList<>();
        @Nullable State state = null;
        for (int i = 0; i < 11; i++) {
            Taken taken = TokenBucket.take(state, 5 * SECOND, SIXTY_A_MINUTE);
            allowed.add(taken.decision().allowed());
            state = taken.state();
        }

        assertThat(allowed.subList(0, 10)).containsOnly(true);
        assertThat(allowed.get(10)).isFalse();
    }

    @Test
    void remainingCountsDownToZero() {
        Taken first = TokenBucket.take(null, 0, SIXTY_A_MINUTE);
        assertThat(first.decision().remaining()).isEqualTo(9);

        State state = first.state();
        for (int i = 0; i < 9; i++) {
            state = TokenBucket.take(state, 0, SIXTY_A_MINUTE).state();
        }
        assertThat(state.tokens()).isZero();
    }

    @Test
    void refillsAtTheRateOfTheQuotaAndKeepsFractions() {
        Quota twoPerSecond = new Quota(2, Duration.ofSeconds(1), 10);
        State empty = new State(0, 0);

        // 2.75 s at 2 tokens a second: 5.5 tokens, one of them taken now.
        Taken taken = TokenBucket.take(empty, 2_750_000, twoPerSecond);

        assertThat(taken.decision().allowed()).isTrue();
        assertThat(taken.state().tokens()).isEqualTo(4.5);
        assertThat(taken.decision().remaining()).isEqualTo(4);
        assertThat(taken.state().atMicros()).isEqualTo(2_750_000);
    }

    @Test
    void neverHoldsMoreThanItsCapacity() {
        Taken taken = TokenBucket.take(new State(0, 0), 3_600 * SECOND, SIXTY_A_MINUTE);

        assertThat(taken.state().tokens()).isEqualTo(9);
        assertThat(taken.decision().untilFull()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void aRefusalSaysWhenTheNextTokenComes() {
        // A quarter of a token: three quarters are missing, at one token a second.
        Taken taken = TokenBucket.take(new State(0.25, 0), 0, SIXTY_A_MINUTE);

        assertThat(taken.decision().allowed()).isFalse();
        assertThat(taken.decision().remaining()).isZero();
        assertThat(taken.decision().retryAfter()).isEqualTo(Duration.ofMillis(750));
        assertThat(taken.decision().untilFull()).isEqualTo(Duration.ofMillis(9_750));
        assertThat(taken.state().tokens()).isEqualTo(0.25);
    }

    @Test
    void aClockThatGoesBackAddsNothing() {
        Taken taken = TokenBucket.take(new State(0, 10 * SECOND), 4 * SECOND, SIXTY_A_MINUTE);

        assertThat(taken.decision().allowed()).isFalse();
        assertThat(taken.state()).isEqualTo(new State(0, 10 * SECOND));
    }

    /**
     * A fixed window of 60 a minute lets a client send 60 requests just before the minute turns and 60 more just after:
     * 120 within a few milliseconds. A token bucket lets through at most its burst plus what refills meanwhile, in any
     * window, wherever the window lies.
     */
    @Test
    void doesNotLetTwiceTheLimitThroughAtTheEdgeOfAWindow() {
        Quota burstOfSixty = new Quota(60, Duration.ofMinutes(1), 60);
        long edge = 60 * SECOND;
        long justBefore = edge - 1_000;
        long justAfter = edge + 1_000;

        int fixedWindow = FixedWindow.sixtyAMinute().take(justBefore, 60)
                + FixedWindow.sixtyAMinute().withCountOf(60, justBefore).take(justAfter, 60);

        @Nullable State state = null;
        int tokenBucket = 0;
        for (long at : new long[] {justBefore, justAfter}) {
            for (int i = 0; i < 60; i++) {
                Taken taken = TokenBucket.take(state, at, burstOfSixty);
                state = taken.state();
                tokenBucket += taken.decision().allowed() ? 1 : 0;
            }
        }

        assertThat(fixedWindow).isEqualTo(120);
        assertThat(tokenBucket).isEqualTo(60);
    }

    /** A client that sends as much as it is allowed, every 10 ms for three minutes, starting at an arbitrary time. */
    @Test
    void aGreedyClientGetsAtMostItsBurstPlusTheRefillInAnyWindow() {
        List<Long> accepted = new ArrayList<>();
        @Nullable State state = null;
        for (long at = 17_345_678; at < 17_345_678 + 180 * SECOND; at += 10_000) {
            while (true) {
                Taken taken = TokenBucket.take(state, at, SIXTY_A_MINUTE);
                state = taken.state();
                if (!taken.decision().allowed()) {
                    break;
                }
                accepted.add(at);
            }
        }

        // The burst of 10, then one token a second: about 10 + 179 in three minutes. Sums of fractions of a token may
        // reach a whole one a step late.
        assertThat(accepted).hasSizeBetween(188, 190);
        for (Duration window : List.of(Duration.ofSeconds(1), Duration.ofSeconds(60))) {
            long length = window.toNanos() / 1_000;
            int limit = (int) (SIXTY_A_MINUTE.burst() + window.toSeconds());
            assertThat(mostInAnyWindow(accepted, length))
                    .as("most requests in any %s", window)
                    .isLessThanOrEqualTo(limit);
        }
    }

    private static int mostInAnyWindow(List<Long> times, long length) {
        int most = 0;
        int start = 0;
        for (int end = 0; end < times.size(); end++) {
            while (times.get(end) - times.get(start) >= length) {
                start++;
            }
            most = Math.max(most, end - start + 1);
        }
        return most;
    }

    /** The fixed window counter the bucket replaces: a count that starts again at every whole minute. */
    private record FixedWindow(long limit, long window, long windowStart, long count) {

        static FixedWindow sixtyAMinute() {
            return new FixedWindow(60, 60 * SECOND, 0, 0);
        }

        FixedWindow withCountOf(long count, long at) {
            return new FixedWindow(limit, window, at - at % window, count);
        }

        /** How many of {@code requests} sent at {@code at} it lets through. */
        int take(long at, int requests) {
            long current = at - at % window;
            long used = current == windowStart ? count : 0;
            return (int) Math.min(requests, limit - used);
        }
    }
}
