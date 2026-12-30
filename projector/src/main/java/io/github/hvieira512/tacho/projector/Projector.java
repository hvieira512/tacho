package io.github.hvieira512.tacho.projector;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * The Kafka side of the projector: reads every partition of one topic, starting where {@link Projection} says
 * it got to, and hands each record over in order. Kafka keeps no position for it; PostgreSQL does.
 */
class Projector {

    private final Map<String, Object> config;
    private final String topic;
    private final Projection projection;
    private volatile KafkaConsumer<String, String> consumer;
    private volatile boolean stopped;

    Projector(String bootstrapServers, String topic, Projection projection) {
        this.config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                // Only events from committed detector transactions; aborted ones are never seen.
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
                // The position is saved with the rows, in PostgreSQL, so Kafka must not keep one of its own.
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                // If a saved position no longer exists in Kafka, fail rather than jump to the end and skip.
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        this.topic = topic;
        this.projection = projection;
    }

    /** Blocks until {@link #stop()} is called; throws if an event can't be applied, leaving it unapplied. */
    void run() {
        run(false);
    }

    /**
     * Like {@link #run()}, but returns once every partition is read up to where it ended when this started: a
     * replay that finishes even while new events keep arriving.
     */
    void runToEnd() {
        run(true);
    }

    private void run(boolean toEnd) {
        try (var consumer = new KafkaConsumer<String, String>(config)) {
            this.consumer = consumer;
            // assign, not subscribe: no consumer group, so Kafka never moves partitions or offsets behind our back.
            // ponytail: partitions are read once at start; restart the projector after adding partitions.
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition()))
                    .toList();
            if (partitions.isEmpty()) {
                throw new IllegalStateException("Topic " + topic + " has no partitions: does it exist?");
            }
            consumer.assign(partitions);
            for (TopicPartition partition : partitions) {
                consumer.seek(partition, projection.nextOffset(partition));
            }
            // With read_committed these are the last committed positions, so the replay never waits on an open transaction.
            Map<TopicPartition, Long> end = toEnd ? consumer.endOffsets(partitions) : Map.of();
            while (!stopped && !(toEnd && reached(consumer, end))) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    projection.apply(record);
                }
            }
        } catch (WakeupException stopped) {
            // stop() was called: nothing to do, every applied event is already committed with its offset.
        }
    }

    private static boolean reached(KafkaConsumer<?, ?> consumer, Map<TopicPartition, Long> end) {
        return end.entrySet().stream().allMatch(e -> consumer.position(e.getKey()) >= e.getValue());
    }

    /** Safe from any thread. */
    void stop() {
        stopped = true;
        var current = consumer;
        if (current != null) current.wakeup();
    }
}
