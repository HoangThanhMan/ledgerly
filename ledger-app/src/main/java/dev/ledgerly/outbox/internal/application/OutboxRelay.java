package dev.ledgerly.outbox.internal.application;

import dev.ledgerly.outbox.internal.persistence.OutboxEventRepository;
import dev.ledgerly.outbox.internal.persistence.OutboxEventRepository.OutboxRow;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves events from the outbox to Kafka, at least once each.
 *
 * <p>One round is one database transaction: lock a batch of unpublished events, send them in order and wait for
 * each acknowledgement, mark them as published, commit. If anything fails, the transaction rolls back and the
 * whole batch is published again by a later round. An event that Kafka already took is then published twice.
 * Losing one is not possible, publishing one twice is: consumers deduplicate on the event id.
 *
 * <p>An event that Kafka refuses for good, such as one larger than the broker accepts, would fail every round and
 * hold back every event behind it. It is parked instead: set aside with the reason, logged and counted, while the
 * round goes on with the next event. A broker that is down is not a reason to park: that round fails as above.
 *
 * <p>The transaction stays open while waiting for Kafka. That is acceptable here and nowhere else: one background
 * thread holds one connection, the locks are on outbox rows only, and every send has a timeout.
 */
@Component
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxEventRepository events;
    private final KafkaEventPublisher publisher;
    private final TransactionTemplate transaction;
    private final OutboxFaults faults;
    private final int batchSize;

    @Autowired
    OutboxRelay(
            OutboxEventRepository events,
            KafkaEventPublisher publisher,
            TransactionTemplate transaction,
            ObjectProvider<OutboxFaults> faults,
            @Value("${ledgerly.outbox.relay.batch-size:100}") int batchSize) {
        this.events = events;
        this.publisher = publisher;
        this.transaction = transaction;
        this.faults = faults.getIfAvailable(() -> OutboxFaults.NONE);
        this.batchSize = batchSize;
    }

    /** Runs rounds until the backlog is empty, and returns how many events were published or parked. */
    int drain() {
        int total = 0;
        int published;
        do {
            published = relayBatch();
            total += published;
        } while (published == batchSize);
        return total;
    }

    /**
     * Publishes one batch of the oldest unpublished events, and parks those Kafka refuses for good.
     *
     * @return how many events were published or parked. Less than the batch size means the backlog is empty.
     * @throws EventPublishException if Kafka did not take an event for a reason that may pass. Nothing was marked as
     *     published or parked.
     */
    int relayBatch() {
        List<UUID> attempted = new ArrayList<>();
        try {
            Integer handled = transaction.execute(status -> {
                List<OutboxRow> batch = events.lockNextBatch(batchSize);
                List<UUID> sent = new ArrayList<>(batch.size());
                // In order, one acknowledgement at a time: if an event fails, no later one has been sent.
                for (OutboxRow event : batch) {
                    attempted.add(event.id());
                    try {
                        publisher.publish(event);
                        sent.add(event.id());
                    } catch (UnpublishableEventException e) {
                        park(event, e);
                    }
                }
                faults.afterSend(sent);
                events.markPublished(sent);
                return batch.size();
            });
            return handled == null ? 0 : handled;
        } catch (RuntimeException e) {
            countFailedAttempt(attempted, e);
            throw e;
        }
    }

    private void park(OutboxRow event, UnpublishableEventException failure) {
        String reason = rootCause(failure).toString();
        events.park(event.id(), reason);
        log.error(
                "Parked outbox event {} ({} on {}): Kafka will never take it. {}",
                event.id(),
                event.eventType(),
                event.topic(),
                reason,
                failure);
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        for (Throwable next = cause.getCause(); next != null; next = next.getCause()) {
            cause = next;
        }
        return cause;
    }

    /** After the rollback, in a statement of its own: inside the failed transaction the count would be undone. */
    private void countFailedAttempt(List<UUID> attempted, RuntimeException failure) {
        if (attempted.isEmpty()) {
            return;
        }
        try {
            events.recordFailedAttempt(attempted);
        } catch (RuntimeException countFailure) {
            failure.addSuppressed(countFailure);
            log.warn("Could not count the failed attempt on {} outbox events", attempted.size(), countFailure);
        }
    }
}
