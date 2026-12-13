package dev.ledgerly.notifications.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.notifications.internal.persistence.NotificationRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Handled events are remembered for two weeks, longer than Kafka can deliver them again, and forgotten afterwards. */
class ProcessedEventsCleanupIT extends AbstractIntegrationTest {

    private final ProcessedEventsCleanupJob cleanup;
    private final NotificationRepository repository;
    private final JdbcClient jdbc;

    ProcessedEventsCleanupIT(
            @Autowired ProcessedEventsCleanupJob cleanup,
            @Autowired NotificationRepository repository,
            @Autowired JdbcClient jdbc) {
        this.cleanup = cleanup;
        this.repository = repository;
        this.jdbc = jdbc;
    }

    @Test
    void recordsOlderThanTheRetentionAreForgottenAndTheOthersStay() {
        UUID fifteenDaysAgo = handled("15 days");
        UUID thirteenDaysAgo = handled("13 days");
        UUID now = handled("0 days");

        assertThat(cleanup.deleteProcessed()).isGreaterThanOrEqualTo(1);

        assertThat(remembered(fifteenDaysAgo)).isFalse();
        assertThat(remembered(thirteenDaysAgo)).isTrue();
        assertThat(remembered(now)).isTrue();
    }

    /** Once forgotten, a delivery of the event is handled as a new one: why the retention outlives Kafka's. */
    @Test
    void forgottenEventIsNoLongerRecognizedAsADuplicate() {
        UUID event = handled("15 days");
        assertThat(repository.markProcessed(event, "TransferCompleted")).isFalse();

        cleanup.deleteProcessed();

        assertThat(repository.markProcessed(event, "TransferCompleted")).isTrue();
    }

    private UUID handled(String ago) {
        UUID event = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO processed_events (event_id, event_type, processed_at)
                        VALUES (:event, 'TransferCompleted', now() - CAST(:ago AS interval))
                        """).param("event", event).param("ago", ago).update();
        return event;
    }

    private boolean remembered(UUID event) {
        return jdbc.sql("SELECT count(*) FROM processed_events WHERE event_id = :event")
                        .param("event", event)
                        .query(Integer.class)
                        .single()
                == 1;
    }
}
