package dev.ledgerly.outbox.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.InvalidTopicException;
import org.apache.kafka.common.errors.NetworkException;
import org.apache.kafka.common.errors.NotLeaderOrFollowerException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaProducerException;

/** Which failures park an event: only those that would come back on every try. */
class KafkaEventPublisherTest {

    private static final ProducerRecord<String, String> RECORD = new ProducerRecord<>("topic", "key", "value");

    @Test
    void recordKafkaRefusesForWhatItIsIsRefusedForGood() {
        assertThat(KafkaEventPublisher.refusedForGood(asTheTemplateReportsIt(new RecordTooLargeException("big"))))
                .isTrue();
        assertThat(KafkaEventPublisher.refusedForGood(asTheTemplateReportsIt(new InvalidTopicException("bad name"))))
                .isTrue();
    }

    @Test
    void brokerThatIsAwayOrSlowIsNotAReasonToPark() {
        assertThat(KafkaEventPublisher.refusedForGood(asTheTemplateReportsIt(new TimeoutException("no metadata"))))
                .isFalse();
        assertThat(KafkaEventPublisher.refusedForGood(asTheTemplateReportsIt(new NetworkException("gone"))))
                .isFalse();
        assertThat(KafkaEventPublisher.refusedForGood(
                        asTheTemplateReportsIt(new NotLeaderOrFollowerException("electing"))))
                .isFalse();
        assertThat(KafkaEventPublisher.refusedForGood(new java.util.concurrent.TimeoutException("no ack in time")))
                .isFalse();
    }

    /** The future of {@code KafkaTemplate.send} fails with the producer's exception wrapped twice. */
    private static ExecutionException asTheTemplateReportsIt(Exception producerFailure) {
        return new ExecutionException(new KafkaProducerException(RECORD, "send failed", producerFailure));
    }
}
