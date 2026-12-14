package dev.ledgerly.ratelimit.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.ratelimit.internal.application.CircuitBreakerSettings;
import dev.ledgerly.ratelimit.internal.application.FailOpenRateLimiter;
import dev.ledgerly.ratelimit.internal.application.InMemoryRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.Quota;
import dev.ledgerly.ratelimit.internal.application.RateLimitStore;
import dev.ledgerly.ratelimit.internal.application.Subject;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RateLimitFilterTest {

    private static final Quota THREE_A_SECOND = new Quota(3, Duration.ofSeconds(1), 3);
    private static final Subject USER =
            new Subject("user:0193b8c4-0000-7000-8000-000000000001", THREE_A_SECOND, "user");

    private final AtomicLong nowMicros = new AtomicLong(1_000_000);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final JsonMapper json = JsonMapper.builder().build();
    private @Nullable Subject subject = USER;
    private RateLimitStore store = new InMemoryRateLimitStore(nowMicros::get);
    private @Nullable RateLimitFilter filter;

    @Test
    void aRequestWithinTheQuotaGoesOnWithItsRateLimitHeaders() throws Exception {
        MockHttpServletResponse response = send();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("RateLimit-Limit")).isEqualTo("3");
        assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("2");
        assertThat(response.getHeader("RateLimit-Reset")).isEqualTo("1");
        assertThat(count("allowed")).isEqualTo(1);
    }

    @Test
    void aRequestOverTheQuotaIsRefusedWithProblemDetailsAndRetryAfter() throws Exception {
        send();
        send();
        send();
        nowMicros.addAndGet(100_000);

        MockHttpServletResponse response = send();

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        // The next token comes in 233 ms: Retry-After is in whole seconds, rounded up.
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("0");
        JsonNode problem = json.readTree(response.getContentAsString());
        assertThat(problem.get("type").asString()).isEqualTo("/problems/rate-limited");
        assertThat(problem.get("status").asInt()).isEqualTo(429);
        assertThat(problem.get("instance").asString()).isEqualTo("/v1/transfers");
        assertThat(problem.get("detail").asString()).contains("user", "3 requests per 1 s");
        assertThat(count("limited")).isEqualTo(1);
    }

    @Test
    void theRefusedRequestNeverReachesTheHandler() throws Exception {
        for (int i = 0; i < 3; i++) {
            send();
        }
        MockFilterChain chain = new MockFilterChain();

        filter().doFilter(request(), new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void anUnauthenticatedRequestIsNotLimitedHere() throws Exception {
        subject = null;

        for (int i = 0; i < 10; i++) {
            MockHttpServletResponse response = send();
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getHeader("RateLimit-Limit")).isNull();
        }
    }

    @Test
    void whenTheStoreFailsTheRequestGoesOnWithoutHeaders() throws Exception {
        store = (key, quota) -> {
            throw new RateLimitStore.TimedOut(new RuntimeException("no answer"));
        };

        MockHttpServletResponse response = send();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("RateLimit-Limit")).isNull();
        assertThat(registry.get("ledgerly.ratelimit.bypassed")
                        .tag("reason", "timeout")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void timesItsOwnWork() throws Exception {
        send();

        assertThat(registry.get("ledgerly.ratelimit.check").timer().count()).isEqualTo(1);
    }

    private MockHttpServletResponse send() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter().doFilter(request(), response, new MockFilterChain());
        return response;
    }

    private RateLimitFilter filter() {
        if (filter != null) {
            return filter;
        }
        FailOpenRateLimiter limiter = new FailOpenRateLimiter(
                store,
                FailOpenRateLimiter.circuitBreaker(new CircuitBreakerSettings(50, 10, 10, Duration.ofSeconds(5), 3)),
                registry);
        filter = new RateLimitFilter(() -> Optional.ofNullable(subject), limiter, json, registry);
        return filter;
    }

    private static MockHttpServletRequest request() {
        return new MockHttpServletRequest("POST", "/v1/transfers");
    }

    private double count(String outcome) {
        return registry.get("ledgerly.ratelimit.requests")
                .tag("outcome", outcome)
                .counter()
                .count();
    }
}
