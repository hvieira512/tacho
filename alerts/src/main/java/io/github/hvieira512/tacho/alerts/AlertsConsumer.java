package io.github.hvieira512.tacho.alerts;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Kafka side of the alerts: reads every partition of {@code job.events} from where {@link Alerting} saved it got
 * to, waits until the projector has passed each event, and hands it over. After a reset (no saved positions) it
 * starts from the newest event, so the phone is never flooded with old alerts.
 */
class AlertsConsumer {

    private static final Logger log = LoggerFactory.getLogger(AlertsConsumer.class);
    /** How often to look again while the projector is behind. */
    private static final Duration WAIT_STEP = Duration.ofMillis(500);
    /** How often to warn while the projector doesn't move. */
    private static final Duration STALLED_WARNING = Duration.ofMinutes(5);

    private final Map<String, Object> config;
    private final String topic;
    private final Alerting alerting;
    private volatile KafkaConsumer<String, String> consumer;
    private volatile boolean stopped;

    AlertsConsumer(String bootstrapServers, String topic, Alerting alerting) {
        this.config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                // Only events from committed detector transactions, as the projector reads them.
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed",
                // The position is saved with the alerts, in PostgreSQL.
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                // A saved position Kafka no longer has is a failure, not a silent jump.
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        this.topic = topic;
        this.alerting = alerting;
    }

    /** Blocks until {@link #stop()} is called or the thread is interrupted; throws if an event can't be handled. */
    void run() {
        boolean interrupted = false;
        try (var consumer = new KafkaConsumer<String, String>(config)) {
            this.consumer = consumer;
            // assign, not subscribe, as the projector does: no consumer group moving partitions behind our back.
            // ponytail: partitions are read once at start; restart after adding partitions.
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition()))
                    .toList();
            if (partitions.isEmpty()) {
                throw new IllegalStateException("Topic " + topic + " has no partitions: does it exist?");
            }
            consumer.assign(partitions);
            Map<Integer, Long> saved = alerting.savedOffsets(topic);
            List<TopicPartition> unsaved = partitions.stream().filter(p -> !saved.containsKey(p.partition())).toList();
            partitions.stream().filter(p -> saved.containsKey(p.partition()))
                    .forEach(p -> consumer.seek(p, saved.get(p.partition())));
            // Never with an empty list: Kafka reads that as every partition, and a restart would skip what it missed.
            if (!unsaved.isEmpty()) {
                consumer.seekToEnd(unsaved);
            }
            for (TopicPartition partition : unsaved) {
                // Saved at once, so an event that lands before the first one is handled isn't skipped by a restart.
                alerting.saveOffset(topic, partition.partition(), consumer.position(partition));
            }
            try {
                poll(consumer);
            } catch (WakeupException stopped) {
                // stop() was called: every handled event is already committed with its offset.
            } catch (InterruptException e) {
                interrupted = true;
            }
            // Closing talks to the broker; with the interrupt flag still set it fails and waits out its whole timeout.
            interrupted |= Thread.interrupted();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void poll(KafkaConsumer<String, String> consumer) {
        while (!stopped) {
            for (var record : consumer.poll(Duration.ofSeconds(1))) {
                if (!awaitProjector(record)) {
                    return;
                }
                alerting.handle(record);
            }
        }
    }

    /**
     * Waits until the projector has applied this event, since the alert reads the job's facts from {@code read}.
     * Both read the same partitions of the same topic, so their offsets compare directly. During a rebuild of
     * {@code read} the projector starts again from 0, and the alerts pause until it is back. False if stopped while
     * waiting.
     */
    private boolean awaitProjector(ConsumerRecord<?, ?> record) {
        long started = System.nanoTime();
        boolean logged = false;
        Duration nextWarning = STALLED_WARNING;
        while (alerting.projectorNextOffset(record.topic(), record.partition()) <= record.offset()) {
            if (!logged) {
                log.info("Waiting for the projector to pass {} partition {} offset {}",
                        record.topic(), record.partition(), record.offset());
                logged = true;
            }
            Duration waited = Duration.ofNanos(System.nanoTime() - started);
            if (waited.compareTo(nextWarning) >= 0) {
                // A rebuild takes minutes; this long, the projector is more likely stopped, and no alert goes out.
                log.warn("Still waiting for the projector after {} minutes, at {} partition {} offset {}: is it running?",
                        waited.toMinutes(), record.topic(), record.partition(), record.offset());
                nextWarning = nextWarning.plus(STALLED_WARNING);
            }
            try {
                Thread.sleep(WAIT_STEP);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            if (stopped) {
                return false;
            }
        }
        return true;
    }

    /** Safe from any thread. */
    void stop() {
        stopped = true;
        var current = consumer;
        if (current != null) current.wakeup();
    }
}
