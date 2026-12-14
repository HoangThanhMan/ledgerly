package dev.ledgerly;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Containers shared by every integration test and by {@code bootTestRun}.
 *
 * <p>The containers are static constants, so each test JVM starts them only once, even when tests create several
 * Spring contexts: Spring calling {@code start()} again has no effect. Testcontainers (Ryuk) removes them when the
 * JVM exits.
 *
 * <p>Closing a context does stop them: Spring Boot closes every container bean of a closing context unless the bean
 * has a destroy method of its own. The other contexts would be left connected to containers that are gone, so
 * tests must not close their context ({@code @DirtiesContext}).
 *
 * <p>Redis is no bean: it is reached through {@code ledgerly.ratelimit.redis.url}, and nothing closes it.
 *
 * <p>Only the address of PostgreSQL comes from its container. The users are those of application.yaml, as in every
 * other environment: the application logs in as {@code ledgerly_app}, Flyway as the owner of the tables. A service
 * connection would log the application in as the container's user, a superuser that row-level security does not
 * hold back.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    /**
     * The owner of the tables, as in application.yaml: the migrations connect with it.
     *
     * <p>Every Spring context keeps its own pool open until the JVM exits, and the application's role is no superuser,
     * so it cannot use the slots PostgreSQL keeps for superusers: the default of 100 connections runs out after about
     * ten contexts. fsync stays off, as in the container's default command.
     */
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:18-alpine"))
            .withUsername("ledgerly")
            .withPassword("ledgerly")
            .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=300");

    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.3.1"));

    /** The rate limits' buckets. Public for the tests that pause it, which must unpause it before they end. */
    public static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:8-alpine")).withExposedPorts(6379);

    /** Where {@link #REDIS} is, started if it is not yet. */
    public static String redisUrl() {
        REDIS.start();
        return "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379);
    }

    @Bean(destroyMethod = "")
    PostgreSQLContainer postgresContainer() {
        return POSTGRES;
    }

    @Bean
    DynamicPropertyRegistrar postgresAddress(PostgreSQLContainer postgres) {
        return registry -> registry.add("spring.datasource.url", postgres::getJdbcUrl);
    }

    @Bean
    DynamicPropertyRegistrar redisAddress() {
        return registry -> registry.add("ledgerly.ratelimit.redis.url", TestcontainersConfiguration::redisUrl);
    }

    @Bean(destroyMethod = "")
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return KAFKA;
    }
}
