package dev.ledgerly.outbox.internal.application;

import dev.ledgerly.outbox.internal.persistence.OutboxEventRepository;
import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes events Kafka took long enough ago, so the outbox holds about a week of events instead of every event ever
 * written. Kafka has them, and the ledger keeps the changes they announced. Unpublished and parked events are never
 * deleted.
 *
 * <p>Several worker instances may run the job at the same time: each batch skips the rows another one is deleting.
 */
@RunsIn(AppRole.WORKER)
@Component
class OutboxCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxCleanupJob.class);

    private final OutboxEventRepository events;
    private final Duration retention;
    private final int batchSize;

    OutboxCleanupJob(
            OutboxEventRepository events,
            @Value("${ledgerly.outbox.cleanup.retention:7d}") Duration retention,
            @Value("${ledgerly.outbox.cleanup.batch-size:1000}") int batchSize) {
        this.events = events;
        this.retention = retention;
        this.batchSize = batchSize;
    }

    @Scheduled(
            fixedDelayString = "${ledgerly.outbox.cleanup.interval:1h}",
            initialDelayString = "${ledgerly.outbox.cleanup.interval:1h}")
    void deleteOldEvents() {
        int deleted = deletePublished();
        if (deleted > 0) {
            log.info("Deleted {} outbox events published more than {} ago", deleted, retention);
        }
    }

    /**
     * Deletes every event published more than the retention ago, one batch per transaction, so no transaction holds
     * many row locks for long.
     *
     * @return how many events were deleted
     */
    int deletePublished() {
        int total = 0;
        int deleted;
        do {
            deleted = events.deletePublishedBefore(retention, batchSize);
            total += deleted;
        } while (deleted == batchSize);
        return total;
    }
}
