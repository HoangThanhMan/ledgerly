package dev.ledgerly;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.ratelimit.internal.web.RateLimitFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * An instance with only the worker role consumes and runs the scheduled jobs, and serves nothing over HTTP but the
 * actuator. The relay is off here as in every test context (see {@link AbstractIntegrationTest}); that it runs only in
 * the worker role is checked by the architecture test.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "ledgerly.roles=worker",
            "ledgerly.outbox.relay.enabled=false",
            "spring.kafka.listener.auto-startup=false"
        })
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
class WorkerRoleIT {

    @Autowired
    ApplicationContext context;

    @Autowired
    RestTestClient client;

    @Test
    void hasTheListenerAndTheJobsAndNoController() {
        assertThat(RoleBeans.controllers(context)).isEmpty();
        assertThat(context.getBeansOfType(RateLimitFilter.class)).isEmpty();
        assertThat(RoleBeans.kafkaListeners(context)).isEqualTo(1);
        assertThat(RoleBeans.scheduledTasks(context))
                .containsExactly(
                        "IdempotencyCleanupJob.deleteExpiredKeys",
                        "OutboxCleanupJob.deleteOldEvents",
                        "PaymentJobScheduler.declineOverdue",
                        "PaymentJobScheduler.screenPending",
                        "ProcessedEventsCleanupJob.deleteOldRecords");
    }

    @Test
    void servesTheActuatorOnly() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
        client.get().uri("/v3/api-docs").exchange().expectStatus().isNotFound();
        client.get().uri("/swagger-ui.html").exchange().expectStatus().isNotFound();
        client.post().uri("/v1/auth/login").exchange().expectStatus().isNotFound();
    }
}
