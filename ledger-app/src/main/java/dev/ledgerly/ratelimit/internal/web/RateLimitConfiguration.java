package dev.ledgerly.ratelimit.internal.web;

import dev.ledgerly.identity.CurrentRequester;
import dev.ledgerly.identity.Merchants;
import dev.ledgerly.ratelimit.internal.application.FailOpenRateLimiter;
import dev.ledgerly.ratelimit.internal.application.InMemoryRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.RateLimitProperties;
import dev.ledgerly.ratelimit.internal.application.RateLimitStore;
import dev.ledgerly.ratelimit.internal.application.RedisRateLimitStore;
import dev.ledgerly.ratelimit.internal.application.RequesterSubjects;
import dev.ledgerly.ratelimit.internal.application.Subjects;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rate limits of the api role. A worker serves no API, so it has none of this and never connects to Redis.
 *
 * <p>The filter is a servlet filter ordered after Spring Security's (at -100): when it runs, the request is
 * authenticated and allowed, and no handler, so no {@code Idempotency-Key}, has been touched yet.
 */
@Configuration(proxyBeanMethods = false)
@RunsIn(AppRole.API)
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RateLimitConfiguration.class);

    /** After Spring Security's filter chain, which Spring Boot orders at -100. */
    static final int FILTER_ORDER = 0;

    @Bean
    RateLimitStore rateLimitStore(RateLimitProperties properties) {
        return switch (properties.store()) {
            case REDIS -> {
                RedisRateLimitStore redis = new RedisRateLimitStore(
                        properties.redis().url(),
                        properties.redis().password(),
                        properties.redis().timeout());
                redis.connectQuietly();
                yield redis;
            }
            case MEMORY -> {
                log.warn("Rate limit buckets are kept in this instance's memory: every api instance lets through the"
                        + " whole quota. Only for measuring; use ledgerly.ratelimit.store=redis otherwise.");
                yield InMemoryRateLimitStore.onSystemTime();
            }
        };
    }

    @Bean
    FailOpenRateLimiter failOpenRateLimiter(
            RateLimitStore store, RateLimitProperties properties, MeterRegistry registry) {
        return new FailOpenRateLimiter(
                store, FailOpenRateLimiter.circuitBreaker(properties.circuitBreaker()), registry);
    }

    @Bean
    Subjects rateLimitSubjects(CurrentRequester requester, Merchants merchants, RateLimitProperties properties) {
        return new RequesterSubjects(requester, merchants, properties);
    }

    @Bean
    RateLimitFilter rateLimitFilter(
            Subjects subjects, FailOpenRateLimiter limiter, JsonMapper json, MeterRegistry registry) {
        return new RateLimitFilter(subjects, limiter, json, registry);
    }

    /**
     * Registers the filter by name: the servlet container takes its filters while the web server starts, before the
     * rest of the context, but the filter needs the database (for plans) and the configuration as it is once the
     * context is ready. The proxy looks the filter up at the first request.
     */
    @Bean
    DelegatingFilterProxyRegistrationBean rateLimitFilterRegistration() {
        DelegatingFilterProxyRegistrationBean registration =
                new DelegatingFilterProxyRegistrationBean("rateLimitFilter");
        registration.setOrder(FILTER_ORDER);
        return registration;
    }
}
