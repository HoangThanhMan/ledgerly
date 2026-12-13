package dev.ledgerly.notifications.internal.application;

import dev.ledgerly.notifications.internal.persistence.NotificationRepository;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Forgets events handled long enough ago, so {@code processed_events} does not grow forever.
 *
 * <p>The record of an event is what makes a second delivery of it a duplicate, so it must outlive every chance of one.
 * Kafka delivers an event again only while the topic still has it: seven days by default. The retention is twice that.
 * Notifications themselves are the users' messages and are kept.
 */
@RunsIn(AppRole.WORKER)
@Component
class ProcessedEventsCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ProcessedEventsCleanupJob.class);

    private final NotificationRepository repository;
    private final Duration retention;
    private final int batchSize;

    ProcessedEventsCleanupJob(
            NotificationRepository repository,
            @Value("${ledgerly.notifications.processed-events.retention:14d}") Duration retention,
            @Value("${ledgerly.notifications.processed-events.cleanup.batch-size:1000}") int batchSize) {
        this.repository = repository;
        this.retention = retention;
        this.batchSize = batchSize;
    }

    @Scheduled(
            fixedDelayString = "${ledgerly.notifications.processed-events.cleanup.interval:1h}",
            initialDelayString = "${ledgerly.notifications.processed-events.cleanup.interval:1h}")
    void deleteOldRecords() {
        int deleted = deleteProcessed();
        if (deleted > 0) {
            log.info("Forgot {} events handled more than {} ago", deleted, retention);
        }
    }

    /**
     * Deletes every record older than the retention, one batch per transaction.
     *
     * @return how many records were deleted
     */
    int deleteProcessed() {
        int total = 0;
        int deleted;
        do {
            deleted = repository.deleteProcessedBefore(retention, batchSize);
            total += deleted;
        } while (deleted == batchSize);
        return total;
    }
}
