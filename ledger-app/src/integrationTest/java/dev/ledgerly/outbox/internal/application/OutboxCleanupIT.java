package dev.ledgerly.outbox.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.outbox.internal.persistence.OutboxEventRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The outbox keeps a week of published events, and every event that still has to be published. */
class OutboxCleanupIT extends AbstractIntegrationTest {

    private final OutboxCleanupJob cleanup;
    private final OutboxEventRepository events;
    private final JdbcClient jdbc;

    OutboxCleanupIT(
            @Autowired OutboxCleanupJob cleanup, @Autowired OutboxEventRepository events, @Autowired JdbcClient jdbc) {
        this.cleanup = cleanup;
        this.events = events;
        this.jdbc = jdbc;
    }

    @Test
    void eventsPublishedBeforeTheRetentionAreDeletedAndTheOthersStay() {
        UUID publishedEightDaysAgo = writtenAndPublished("8 days");
        UUID publishedSixDaysAgo = writtenAndPublished("6 days");
        UUID neverPublished = writtenDaysAgo(30);
        UUID parked = writtenDaysAgo(30);
        events.park(parked, "RecordTooLargeException: too large");

        assertThat(cleanup.deletePublished()).isGreaterThanOrEqualTo(1);

        assertThat(exists(publishedEightDaysAgo)).isFalse();
        assertThat(exists(publishedSixDaysAgo)).isTrue();
        assertThat(exists(neverPublished)).isTrue();
        assertThat(exists(parked)).isTrue();
    }

    @Test
    void deletesInBatchesUntilNothingIsLeft() {
        jdbc.sql("""
                        INSERT INTO outbox_events (topic, aggregate_type, aggregate_id, event_type, event_version,
                            payload, created_at, published_at)
                        SELECT 'test.cleanup.batches', 'Order', gen_random_uuid(), 'OrderPlaced', 1, '{}',
                            now() - interval '9 days', now() - interval '9 days'
                        FROM generate_series(1, 2500)
                        """).update();

        assertThat(cleanup.deletePublished()).isGreaterThanOrEqualTo(2500);

        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE topic = 'test.cleanup.batches'")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    private UUID writtenAndPublished(String ago) {
        UUID id = writtenDaysAgo(30);
        jdbc.sql("UPDATE outbox_events SET published_at = now() - CAST(:ago AS interval) WHERE id = :id")
                .param("ago", ago)
                .param("id", id)
                .update();
        return id;
    }

    private UUID writtenDaysAgo(int days) {
        UUID id = events.insert("test.cleanup", "Order", UUID.randomUUID(), "OrderPlaced", 1, "{}", "{}");
        jdbc.sql("UPDATE outbox_events SET created_at = now() - make_interval(days => :days) WHERE id = :id")
                .param("days", days)
                .param("id", id)
                .update();
        return id;
    }

    private boolean exists(UUID id) {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE id = :id")
                        .param("id", id)
                        .query(Integer.class)
                        .single()
                == 1;
    }
}
