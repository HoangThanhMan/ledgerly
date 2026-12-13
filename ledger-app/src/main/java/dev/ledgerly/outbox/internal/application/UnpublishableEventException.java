package dev.ledgerly.outbox.internal.application;

import java.util.UUID;

/**
 * Kafka refuses the event itself, whatever state the broker is in, or the event cannot even be put in a record.
 * Sending it again would fail the same way, so it is parked instead of retried. Nothing of it reached the broker.
 */
public class UnpublishableEventException extends EventPublishException {

    private static final long serialVersionUID = 1L;

    UnpublishableEventException(UUID eventId, String topic, Throwable cause) {
        super("event " + eventId + " is refused for good by topic " + topic, cause);
    }
}
