package dev.ledgerly.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.TestcontainersConfiguration;
import dev.ledgerly.ratelimit.internal.application.CircuitBreakerSettings;
import dev.ledgerly.ratelimit.internal.application.Decision;
import dev.ledgerly.ratelimit.internal.application.FailOpenRateLimiter;
import dev.ledgerly.ratelimit.internal.application.InMemoryRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.Quota;
import dev.ledgerly.ratelimit.internal.application.RateLimitStore;
import dev.ledgerly.ratelimit.internal.application.RedisRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.Subject;
import dev.ledgerly.ratelimit.internal.web.RateLimitFilter;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bucket in Redis, and two api instances sharing it: two filters, each with a store and a connection of its own,
 * as two instances would have. The same test with each instance's buckets in memory shows why that is needed.
 */
class SharedBucketIT {

    /** 50 requests a second on average, 50 at once. */
    private static final Quota QUOTA = new Quota(50, Duration.ofSeconds(1), 50);

    private static final Duration HAMMERING = Duration.ofSeconds(3);

    private final List<AutoCloseable> stores = new ArrayList<>();

    @AfterEach
    void closeStores() throws Exception {
        for (AutoCloseable store : stores) {
            store.close();
        }
    }

    @Test
    void aNewBucketLetsExactlyItsBurstThroughAndSaysWhenToRetry() {
        RateLimitStore store = redis();
        String key = "test:" + UUID.randomUUID();
        Quota fivePerMinute = new Quota(5, Duration.ofMinutes(1), 5);

        List<Decision> decisions = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            decisions.add(store.take(key, fivePerMinute));
        }

        assertThat(decisions.subList(0, 5)).allMatch(Decision::allowed);
        assertThat(decisions.subList(0, 5)).extracting(Decision::remaining).containsExactly(4L, 3L, 2L, 1L, 0L);
        Decision refused = decisions.get(5);
        assertThat(refused.allowed()).isFalse();
        // One token every 12 s, and the last one was taken a moment ago.
        assertThat(refused.retryAfter()).isBetween(Duration.ofSeconds(11), Duration.ofSeconds(12));
    }

    @Test
    void refillsWithTheTimeOfRedis() throws InterruptedException {
        RateLimitStore store = redis();
        String key = "test:" + UUID.randomUUID();
        Quota tenPerSecond = new Quota(10, Duration.ofSeconds(1), 2);
        store.take(key, tenPerSecond);
        store.take(key, tenPerSecond);
        assertThat(store.take(key, tenPerSecond).allowed()).isFalse();

        Thread.sleep(150);

        assertThat(store.take(key, tenPerSecond).allowed()).isTrue();
    }

    @Test
    void everyBucketHasATimeToLive() {
        RateLimitStore store = redis();
        String key = "test:" + UUID.randomUUID();
        Quota quota = new Quota(60, Duration.ofMinutes(1), 20);

        store.take(key, quota);

        try (RedisClient client = RedisClient.create(TestcontainersConfiguration.redisUrl());
                StatefulRedisConnection<String, String> connection = client.connect()) {
            long ttl = connection.sync().pttl("ratelimit:" + key);
            // One token is missing: full again in 1 s, plus a second of margin.
            assertThat(ttl).isBetween(1_000L, 2_000L);
        }
    }

    @Test
    void twoInstancesSharingRedisLetThroughOnlyTheQuota() throws InterruptedException {
        Result result = hammer(this::redis);

        System.out.printf(
                "Redis: %d of %d requests let through in %d ms, the quota allows at most %d%n",
                result.allowed(), result.sent(), result.elapsed().toMillis(), result.mostAllowed());
        assertThat(result.allowed()).isLessThanOrEqualTo(result.mostAllowed());
        assertThat(result.allowed()).isGreaterThanOrEqualTo((int) (0.9 * result.refilled()));
    }

    /** The problem the shared store solves: each instance counts on its own, so two let through twice the quota. */
    @Test
    void twoInstancesCountingInMemoryLetThroughTwiceTheQuota() throws InterruptedException {
        Result result = hammer(InMemoryRateLimitStore::onSystemTime);

        System.out.printf(
                "Memory: %d of %d requests let through in %d ms, the quota allows at most %d%n",
                result.allowed(), result.sent(), result.elapsed().toMillis(), result.mostAllowed());
        assertThat(result.allowed()).isGreaterThan((int) (1.8 * result.refilled()));
        assertThat(result.allowed()).isLessThanOrEqualTo(2 * result.mostAllowed());
    }

    private record Result(int sent, int allowed, Duration elapsed) {

        /** Tokens added while the test ran. */
        long refilled() {
            return (long) (QUOTA.tokensPerSecond() * elapsed.toNanos() / 1e9);
        }

        /** The burst plus what refilled: the most a single bucket lets through in that time. */
        int mostAllowed() {
            return (int) (QUOTA.burst() + refilled() + 1);
        }
    }

    /** Two filters, four threads each, sending as fast as they can for {@link #HAMMERING}. */
    private Result hammer(Supplier<RateLimitStore> stores) throws InterruptedException {
        Subject merchant = new Subject("merchant:" + UUID.randomUUID(), QUOTA, "merchant");
        List<RateLimitFilter> filters = List.of(filter(stores.get(), merchant), filter(stores.get(), merchant));
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger allowed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (RateLimitFilter filter : filters) {
            for (int i = 0; i < 4; i++) {
                threads.add(Thread.ofPlatform().start(() -> {
                    try {
                        start.await();
                        long end = System.nanoTime() + HAMMERING.toNanos();
                        while (System.nanoTime() < end) {
                            sent.incrementAndGet();
                            filter.doFilter(
                                    new MockHttpServletRequest("GET", "/v1/payments"),
                                    new MockHttpServletResponse(),
                                    (request, response) -> allowed.incrementAndGet());
                        }
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }));
            }
        }
        long began = System.nanoTime();
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
        return new Result(sent.get(), allowed.get(), Duration.ofNanos(System.nanoTime() - began));
    }

    private RateLimitFilter filter(RateLimitStore store, Subject subject) {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        FailOpenRateLimiter limiter = new FailOpenRateLimiter(
                store,
                FailOpenRateLimiter.circuitBreaker(new CircuitBreakerSettings(50, 20, 10, Duration.ofSeconds(5), 3)),
                registry);
        return new RateLimitFilter(
                () -> Optional.of(subject), limiter, JsonMapper.builder().build(), registry);
    }

    private RedisRateLimitStore redis() {
        RedisRateLimitStore store =
                new RedisRateLimitStore(TestcontainersConfiguration.redisUrl(), null, Duration.ofMillis(200));
        store.connectQuietly();
        stores.add(store);
        return store;
    }
}
