package dev.ledgerly.ratelimit.internal.application;

import dev.ledgerly.identity.Merchants.Plan;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code ledgerly.ratelimit}: where the buckets are kept and how full they are. The values live in application.yaml.
 *
 * @param store where the buckets are kept
 * @param redis how to reach Redis, when the store is Redis
 * @param circuitBreaker when to stop asking Redis
 * @param plans the quota of a merchant on each plan, for requests made with its API keys
 * @param users the quota of each user, for requests made with an access token
 * @param planCacheTtl how long an instance keeps a merchant's plan before reading it again
 */
@ConfigurationProperties("ledgerly.ratelimit")
public record RateLimitProperties(
        Store store,
        Redis redis,
        CircuitBreakerSettings circuitBreaker,
        Map<Plan, Quota> plans,
        Quota users,
        Duration planCacheTtl) {

    /** Where the buckets are kept. */
    public enum Store {
        /** In Redis, shared by every api instance. */
        REDIS,
        /** In each instance's memory: N instances let through N times the quota. Only for measuring that. */
        MEMORY
    }

    /**
     * How to reach Redis.
     *
     * @param url such as {@code redis://localhost:6379}
     * @param password Redis's password, empty if it has none
     * @param timeout how long a command, or connecting, may take before the request goes through unlimited
     */
    public record Redis(String url, @Nullable String password, Duration timeout) {}
}
