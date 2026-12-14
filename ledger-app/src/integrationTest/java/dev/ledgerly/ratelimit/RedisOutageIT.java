package dev.ledgerly.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import dev.ledgerly.ratelimit.internal.application.CircuitBreakerSettings;
import dev.ledgerly.ratelimit.internal.application.FailOpenRateLimiter;
import dev.ledgerly.ratelimit.internal.application.Quota;
import dev.ledgerly.ratelimit.internal.application.RedisRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.Subject;
import dev.ledgerly.ratelimit.internal.web.RateLimitFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis that hangs ({@code docker pause}) and Redis that dies ({@code docker kill}) and comes back. Requests must go
 * through in both cases, and once the circuit is open, without waiting for Redis.
 *
 * <p>A Redis of its own, on a fixed port: a restarted container may otherwise come back on another port.
 */
class RedisOutageIT {

    private static final Quota QUOTA = new Quota(5, Duration.ofMinutes(1), 5);
    private static final Duration TIMEOUT = Duration.ofMillis(200);

    private static int port;
    private static GenericContainer<?> redis;

    private RedisRateLimitStore store;
    private SimpleMeterRegistry registry;
    private RateLimitFilter filter;

    @BeforeAll
    static void startRedis() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        redis = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
                .withExposedPorts(6379)
                .withCreateContainerCmdModifier(command -> Objects.requireNonNull(command.getHostConfig())
                        .withPortBindings(new PortBinding(Ports.Binding.bindPort(port), new ExposedPort(6379))));
        redis.start();
    }

    @AfterAll
    static void stopRedis() {
        redis.stop();
    }

    @BeforeEach
    void newInstance() {
        store = new RedisRateLimitStore("redis://localhost:" + port, null, TIMEOUT);
        registry = new SimpleMeterRegistry();
        FailOpenRateLimiter limiter = new FailOpenRateLimiter(
                store,
                FailOpenRateLimiter.circuitBreaker(new CircuitBreakerSettings(50, 20, 10, Duration.ofSeconds(2), 3)),
                registry);
        Subject merchant = new Subject("merchant:" + UUID.randomUUID(), QUOTA, "merchant");
        filter = new RateLimitFilter(
                () -> Optional.of(merchant), limiter, JsonMapper.builder().build(), registry);
    }

    @AfterEach
    void closeStore() {
        store.close();
    }

    @Test
    void whileRedisHangsRequestsGoThroughAndOnceTheCircuitIsOpenWithoutWaiting() throws Exception {
        double[] healthy = timeRequests(200);
        docker().pauseContainerCmd(redis.getContainerId()).exec();
        try {
            // Until the circuit opens, each request waits out the timeout.
            AtomicInteger through = new AtomicInteger();
            double[] opening = new double[12];
            for (int i = 0; i < opening.length; i++) {
                opening[i] = timeRequest(through);
            }
            assertThat(through).hasValue(opening.length);
            assertThat(circuitState()).isEqualTo(2);

            double[] open = timeRequests(1_000);

            System.out.printf(
                    "Filter time, ms. Redis answering: p50 %.3f, p99 %.3f, max %.3f. Redis paused, circuit opening:"
                            + " %s. Circuit open: p50 %.3f, p99 %.3f, max %.3f%n",
                    percentile(healthy, 50),
                    percentile(healthy, 99),
                    percentile(healthy, 100),
                    Arrays.toString(
                            Arrays.stream(opening).map(ms -> Math.round(ms)).toArray()),
                    percentile(open, 50),
                    percentile(open, 99),
                    percentile(open, 100));
            assertThat(bypassed("timeout")).isGreaterThanOrEqualTo(10);
            assertThat(bypassed("circuit_open")).isGreaterThanOrEqualTo(1_000);
            // The window holds 20 calls, the 10 failures make half of them: the 11th request no longer waits.
            assertThat(percentile(Arrays.copyOf(opening, 10), 0)).isGreaterThanOrEqualTo(TIMEOUT.toMillis() * 0.9);
            assertThat(opening[10]).isLessThan(5);
            assertThat(percentile(open, 99)).isLessThan(5);
        } finally {
            docker().unpauseContainerCmd(redis.getContainerId()).exec();
        }
    }

    @Test
    void afterRedisDiesAndComesBackTheLimitAppliesAgain() throws Exception {
        docker().killContainerCmd(redis.getContainerId()).exec();
        try {
            AtomicInteger through = new AtomicInteger();
            for (int i = 0; i < 30; i++) {
                timeRequest(through);
            }
            assertThat(through).hasValue(30);
            assertThat(bypassed("error") + bypassed("timeout")).isGreaterThanOrEqualTo(10);
            assertThat(circuitState()).isEqualTo(2);
        } finally {
            docker().startContainerCmd(redis.getContainerId()).exec();
        }

        // The client reconnects within a second, the circuit lets trial calls through after two: then the burst
        // of 5 is all a new bucket lets through again.
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        int status = 0;
        while (System.nanoTime() < deadline && status != 429) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest("GET", "/v1/payments"), response, (req, res) -> {});
            status = response.getStatus();
            Thread.sleep(20);
        }
        assertThat(status).isEqualTo(429);
        assertThat(circuitState()).isZero();
    }

    private double[] timeRequests(int count) throws Exception {
        AtomicInteger through = new AtomicInteger();
        double[] millis = new double[count];
        for (int i = 0; i < count; i++) {
            millis[i] = timeRequest(through);
        }
        return millis;
    }

    /** Sends one request, counts it if it reached the handler, and returns how long the filter took, in ms. */
    private double timeRequest(AtomicInteger through) throws Exception {
        long start = System.nanoTime();
        filter.doFilter(
                new MockHttpServletRequest("GET", "/v1/payments"),
                new MockHttpServletResponse(),
                (request, response) -> through.incrementAndGet());
        return (System.nanoTime() - start) / 1e6;
    }

    private static double percentile(double[] values, int percent) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int index = (int) Math.ceil(percent / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, index)];
    }

    private double bypassed(String reason) {
        return registry.get("ledgerly.ratelimit.bypassed")
                .tag("reason", reason)
                .counter()
                .count();
    }

    private double circuitState() {
        return registry.get("ledgerly.ratelimit.circuit.state").gauge().value();
    }

    private static com.github.dockerjava.api.DockerClient docker() {
        return DockerClientFactory.instance().client();
    }
}
