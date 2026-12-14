package dev.ledgerly;

import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;

/**
 * Base class for {@code ledger-app} integration tests: full Spring context with real PostgreSQL and Kafka, served
 * over HTTP on a random port. Tests that call the API inject a {@code RestTestClient} bound to that port.
 *
 * <p>Spring caches contexts by configuration, so subclasses that add no configuration of their own share one context.
 * A subclass with its own configuration (e.g. {@code @MockitoBean}) gets a new context, but still shares the
 * containers through {@link TestcontainersConfiguration}.
 *
 * <p>The outbox relay is not scheduled. Contexts stay cached, and so alive, for the whole test run: a relay in each
 * would publish the events of whichever test happens to be running. Tests that are about the relay call it
 * directly, and the one test of the scheduler cancels its relay when it is done. For the same reason the
 * notifications listener does not start: only the notifications tests start it, in a context of their own.
 *
 * <p>The payment jobs are not scheduled either, so a payment stays pending until a test screens or sweeps it by
 * calling the jobs.
 *
 * <p>Passwords are hashed with the cheapest BCrypt cost: tests sign up hundreds of users, and at the production cost
 * hashing alone would take tens of seconds.
 *
 * <p>The rate limits are on, in the Redis of {@link TestcontainersConfiguration}, but too high to refuse anything:
 * tests send hundreds of requests as one user. The tests of the limits set their own.
 *
 * <p>Never close a context during the run, so no {@code @DirtiesContext}: when a context closes, Spring Boot stops
 * the containers it holds as beans, and those are the containers every other context is still connected to.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "ledgerly.outbox.relay.enabled=false",
            "ledgerly.payments.jobs.enabled=false",
            "spring.kafka.listener.auto-startup=false",
            "ledgerly.security.password.bcrypt-strength=4",
            "ledgerly.ratelimit.users.limit=1000000",
            "ledgerly.ratelimit.users.burst=1000000",
            "ledgerly.ratelimit.plans.free.limit=1000000",
            "ledgerly.ratelimit.plans.free.burst=1000000",
            "ledgerly.ratelimit.plans.pro.limit=1000000",
            "ledgerly.ratelimit.plans.pro.burst=1000000"
        })
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
public abstract class AbstractIntegrationTest {}
