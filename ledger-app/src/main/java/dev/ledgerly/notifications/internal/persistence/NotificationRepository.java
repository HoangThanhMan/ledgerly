package dev.ledgerly.notifications.internal.persistence;

import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationRepository {

    private final JdbcClient jdbc;

    public NotificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Remembers the event as handled.
     *
     * @return false if it was remembered before, which makes this delivery a duplicate
     */
    public boolean markProcessed(UUID eventId, String eventType) {
        int inserted = jdbc.sql("""
                        INSERT INTO processed_events (event_id, event_type)
                        VALUES (:eventId, :eventType)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .update();
        return inserted == 1;
    }

    /**
     * Forgets up to {@code limit} events handled more than {@code age} ago, oldest first. Rows another transaction has
     * locked are skipped.
     *
     * @return how many records were deleted
     */
    public int deleteProcessedBefore(Duration age, int limit) {
        return jdbc.sql("""
                        DELETE FROM processed_events
                        WHERE event_id IN (
                            SELECT event_id FROM processed_events
                            WHERE processed_at < now() - make_interval(secs => :seconds)
                            ORDER BY processed_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED)
                        """)
                .param("seconds", age.toSeconds())
                .param("limit", limit)
                .update();
    }

    public void insertNotification(UUID accountId, String message) {
        jdbc.sql("INSERT INTO notifications (account_id, message) VALUES (:accountId, :message)")
                .param("accountId", accountId)
                .param("message", message)
                .update();
    }
}
