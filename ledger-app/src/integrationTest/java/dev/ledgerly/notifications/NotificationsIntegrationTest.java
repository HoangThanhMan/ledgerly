package dev.ledgerly.notifications;

import static java.util.Objects.requireNonNull;
import static org.awaitility.Awaitility.await;

import dev.ledgerly.AbstractIntegrationTest;
import dev.ledgerly.contracts.Topics;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.TestPropertySource;

/**
 * Base class of the notifications tests: one context in which the listener runs, as in a worker, and every span is
 * kept.
 *
 * <p>Other tests put events on the same topic, copies included, and the listener reads them all from the start of the
 * topic. Each test begins once the listener has caught up, so what it counts afterwards is its own.
 */
@TestPropertySource(
        properties = {"spring.kafka.listener.auto-startup=true", "management.tracing.sampling.probability=1.0"})
@Import(SpanCollector.class)
abstract class NotificationsIntegrationTest extends AbstractIntegrationTest {

    static final Duration PATIENCE = Duration.ofSeconds(30);

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Value("${spring.kafka.consumer.group-id}")
    private String group;

    @BeforeEach
    void waitUntilTheListenerHasCaughtUp() {
        try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
            await().atMost(PATIENCE).until(() -> unread(admin) == 0);
        }
    }

    /** Records on the topic that the group has not committed yet. */
    private long unread(Admin admin) throws ExecutionException, InterruptedException {
        TopicDescription topic = requireNonNull(admin.describeTopics(List.of(Topics.TRANSFERS))
                .allTopicNames()
                .get()
                .get(Topics.TRANSFERS));
        List<TopicPartition> partitions = topic.partitions().stream()
                .map(partition -> new TopicPartition(Topics.TRANSFERS, partition.partition()))
                .toList();
        Map<TopicPartition, OffsetAndMetadata> committed = admin.listConsumerGroupOffsets(group)
                .partitionsToOffsetAndMetadata()
                .get();
        Map<TopicPartition, Long> ends = admin
                .listOffsets(
                        partitions.stream().collect(Collectors.toMap(Function.identity(), p -> OffsetSpec.latest())))
                .all()
                .get()
                .entrySet()
                .stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey, entry -> entry.getValue().offset()));
        return partitions.stream()
                .mapToLong(partition -> {
                    OffsetAndMetadata done = committed.get(partition);
                    return requireNonNull(ends.get(partition)) - (done == null ? 0 : done.offset());
                })
                .sum();
    }
}
