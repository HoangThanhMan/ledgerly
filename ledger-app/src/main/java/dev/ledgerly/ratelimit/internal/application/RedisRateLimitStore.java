package dev.ledgerly.ratelimit.internal.application;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.Delay;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Buckets in Redis, shared by every api instance. One Lua script reads, refills and takes from a bucket, so two
 * instances that take from the same bucket at once cannot both spend its last token, and it reads the time from Redis,
 * so instances whose clocks differ still agree.
 *
 * <p>Every command times out after {@code timeout}, and so does connecting. While the connection is down, commands
 * fail at once instead of waiting in a queue, and the client tries to reconnect every second.
 */
public final class RedisRateLimitStore implements RateLimitStore, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimitStore.class);
    private static final String KEY_PREFIX = "ratelimit:";
    private static final String SCRIPT = script();

    private final ClientResources resources;
    private final RedisClient client;
    private final ReentrantLock connecting = new ReentrantLock();
    private final Duration timeout;
    private volatile @Nullable StatefulRedisConnection<String, String> connection;
    private volatile @Nullable String scriptSha;

    /**
     * A store that connects on first use, or on {@link #connectQuietly()}.
     *
     * @param uri where Redis is, such as {@code redis://localhost:6379}
     * @param password Redis's password, or null if it has none (or the URI holds it)
     * @param timeout how long a command, or connecting, may take
     */
    public RedisRateLimitStore(String uri, @Nullable String password, Duration timeout) {
        RedisURI address = RedisURI.create(uri);
        if (password != null && !password.isEmpty()) {
            address.setAuthentication(password.toCharArray());
        }
        address.setTimeout(timeout);
        this.timeout = timeout;
        this.resources = ClientResources.builder()
                .reconnectDelay(Delay.constant(Duration.ofSeconds(1)))
                .build();
        this.client = RedisClient.create(resources, address);
        client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(SocketOptions.builder().connectTimeout(timeout).build())
                .timeoutOptions(TimeoutOptions.enabled(timeout))
                .build());
    }

    /** Connects now, so the first request does not wait for it. A failure is only logged: requests go on unlimited. */
    public void connectQuietly() {
        try {
            commands();
        } catch (RuntimeException e) {
            log.warn(
                    "Redis for the rate limits is not reachable yet; requests are not limited until it is: {}",
                    e.getMessage());
        }
    }

    @Override
    public Decision take(String key, Quota quota) {
        try {
            List<Object> reply = evaluate(
                    commands(),
                    KEY_PREFIX + key,
                    Long.toString(quota.burst()),
                    Double.toString(quota.tokensPerSecond()));
            return new Decision(
                    number(reply, 0) == 1,
                    number(reply, 1),
                    Duration.ofNanos(number(reply, 2) * 1_000),
                    Duration.ofNanos(number(reply, 3) * 1_000));
        } catch (RedisCommandTimeoutException e) {
            throw new TimedOut(e);
        }
    }

    private List<Object> evaluate(RedisCommands<String, String> redis, String key, String... args) {
        String sha = scriptSha;
        if (sha != null) {
            try {
                return redis.evalsha(sha, ScriptOutputType.MULTI, new String[] {key}, args);
            } catch (RedisNoScriptException e) {
                // Redis restarted and forgot the script: EVAL below loads it again.
            }
        }
        List<Object> reply = redis.eval(SCRIPT, ScriptOutputType.MULTI, new String[] {key}, args);
        scriptSha = redis.digest(SCRIPT);
        return reply;
    }

    /**
     * The connection, opened on first use. Only one request opens it; the others wait for it, at most the timeout,
     * as long as they would wait for a command.
     */
    private RedisCommands<String, String> commands() {
        StatefulRedisConnection<String, String> current = connection;
        if (current != null) {
            return current.sync();
        }
        try {
            if (!connecting.tryLock(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new RedisException("Another request is still connecting to Redis");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RedisException("Interrupted while waiting for the connection to Redis", e);
        }
        try {
            current = connection;
            if (current == null) {
                current = client.connect();
                connection = current;
            }
            return current.sync();
        } finally {
            connecting.unlock();
        }
    }

    private static long number(List<Object> reply, int index) {
        return ((Number) reply.get(index)).longValue();
    }

    @Override
    public void close() {
        StatefulRedisConnection<String, String> current = connection;
        if (current != null) {
            current.close();
        }
        client.shutdown(Duration.ZERO, Duration.ofSeconds(2));
        var _ = resources.shutdown();
    }

    private static String script() {
        try (InputStream in = RedisRateLimitStore.class.getResourceAsStream("/ratelimit/token-bucket.lua")) {
            if (in == null) {
                throw new IllegalStateException("ratelimit/token-bucket.lua is missing from the classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
