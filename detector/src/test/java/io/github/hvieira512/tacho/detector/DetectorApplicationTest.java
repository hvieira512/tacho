package io.github.hvieira512.tacho.detector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/**
 * The real app, with its real {@code application.yaml} and exactly-once, against a real broker: a snapshot delivered
 * twice still gives each event once to a {@code read_committed} reader.
 */
@SpringBootTest
class DetectorApplicationTest {

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    private static final Path SAMPLES = Path.of("../schemas/samples").toAbsolutePath().normalize();
    private static final String BOARD = "greenhouse:riskified";

    @BeforeAll
    static void startKafkaAndCreateTopics() throws Exception {
        KAFKA.start();
        // Topics are made explicitly, as the compose topics job does; nothing relies on auto-creation.
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                    new NewTopic(DetectorTopology.SNAPSHOTS, 1, (short) 1),
                    new NewTopic(DetectorTopology.EVENTS, 1, (short) 1),
                    new NewTopic(DetectorTopology.BOARD_EVENTS, 1, (short) 1),
                    new NewTopic(DetectorTopology.BOARD_STATUS, 1, (short) 1),
                    new NewTopic(DetectorTopology.DEAD_LETTERS, 1, (short) 1))).all().get();
        }
    }

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry registry) throws Exception {
        Path stateDir = Files.createTempDirectory("detector-state");
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.kafka.streams.state-dir", stateDir::toString);
    }

    @Test
    void the_same_snapshot_twice_gives_its_events_once() throws Exception {
        byte[] snapshot = Files.readAllBytes(SAMPLES.resolve("board.snapshot.v1.full.json"));
        try (var producer = new KafkaProducer<>(Map.<String, Object>of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                new StringSerializer(), new ByteArraySerializer())) {
            producer.send(new ProducerRecord<>(DetectorTopology.SNAPSHOTS, BOARD, snapshot)).get();
            producer.send(new ProducerRecord<>(DetectorTopology.SNAPSHOTS, BOARD, snapshot)).get();
        }

        awaitDetectorCommitted(2);

        List<String> keys = readCommittedEventKeys();
        assertEquals(List.of("greenhouse:riskified:4253389005", "greenhouse:riskified:4253391120", "greenhouse:riskified:4253399871"), keys);
    }

    /** Waits until the detector's transaction covering both snapshots has committed. */
    private static void awaitDetectorCommitted(long offset) throws Exception {
        TopicPartition partition = new TopicPartition(DetectorTopology.SNAPSHOTS, 0);
        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            while (Instant.now().isBefore(deadline)) {
                OffsetAndMetadata committed = admin.listConsumerGroupOffsets("tacho-detector")
                        .partitionsToOffsetAndMetadata().get().get(partition);
                if (committed != null && committed.offset() >= offset) {
                    return;
                }
                Thread.sleep(200);
            }
        }
        throw new AssertionError("detector did not commit offset " + offset + " within 60 seconds");
    }

    private static List<String> readCommittedEventKeys() {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        List<String> keys = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new ByteArrayDeserializer())) {
            consumer.subscribe(List.of(DetectorTopology.EVENTS));
            Instant deadline = Instant.now().plus(Duration.ofSeconds(5));
            while (Instant.now().isBefore(deadline)) {
                for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(500))) {
                    keys.add(record.key());
                }
            }
        }
        return keys;
    }
}
