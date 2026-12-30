package io.github.hvieira512.tacho.poller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.readers.FakeGreenhouse;
import io.github.hvieira512.tacho.readers.FeedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** The whole poller, against a real Kafka, a real PostgreSQL with the real migrations, and a fake Greenhouse. */
@SpringBootTest(properties = {"tacho.poller.interval=PT1S", "tacho.poller.max-jitter=PT0S"})
class PollerTest {

    private static final String BOARD = "greenhouse:complyadvantage";
    private static final String POLLER_PASSWORD = "poller-test";

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    static final MockWebServer GREENHOUSE = new MockWebServer();

    // Started before Spring, because the context needs their addresses and the poller starts polling at once.
    static {
        Startables.deepStart(KAFKA, POSTGRES).join();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of("poller_password", POLLER_PASSWORD, "projector_password", "projector-test", "api_password", "api-test", "alerts_password", "alerts-test"))
                .load()
                .migrate();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(Poller.TOPIC, 6, (short) 1))).all().get();
            GREENHOUSE.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    if (request.getUrl().encodedPath().equals("/robots.txt")) {
                        return new MockResponse.Builder().code(404).build();
                    }
                    // Every board answers with the same recording, the same each time.
                    return new MockResponse.Builder()
                            .addHeader("Content-Type", "application/json")
                            .body(recording())
                            .build();
                }
            });
            GREENHOUSE.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @TestBean(name = "greenhouse")
    FeedReader greenhouse;

    static FeedReader greenhouse() {
        return FakeGreenhouse.reader(GREENHOUSE.url("/"));
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> POLLER_PASSWORD);
    }

    @Autowired
    JdbcClient db;

    @Test
    void sendsAFullSnapshotThenAnUnchangedMarker() {
        List<ConsumerRecord<String, String>> records = readBoard(2);

        BoardSnapshot.Full full = assertInstanceOf(BoardSnapshot.Full.class, parse(records.get(0)));
        assertTrue(full.complete());
        assertEquals(3, full.jobs().size());
        assertEquals("complyadvantage", full.companyId());
        BoardSnapshot.Unchanged unchanged = assertInstanceOf(BoardSnapshot.Unchanged.class, parse(records.get(1)));
        assertEquals(full.snapshotId(), unchanged.sameAs());
        assertTrue(unchanged.takenAt().isAfter(full.takenAt()));
    }

    @Test
    void thePollerMayReadRefButNotWriteIt() {
        assertTrue(db.sql("select count(*) from ref.board").query(Long.class).single() > 0);

        DataAccessException refused = assertThrows(
                DataAccessException.class, () -> db.sql("update ref.board set status = 'retired'").update());
        assertTrue(refused.getMostSpecificCause().getMessage().contains("permission denied"), refused.getMessage());
    }

    private static List<ConsumerRecord<String, String>> readBoard(int count) {
        Properties config = new Properties();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, UUID.randomUUID().toString());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(Poller.TOPIC));
            Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
            while (found.size() < count && Instant.now().isBefore(deadline)) {
                // The key is the board id, so every snapshot of a board lands on one partition, in order.
                consumer.poll(Duration.ofMillis(500)).forEach(r -> {
                    if (r.key().equals(BOARD)) {
                        found.add(r);
                    }
                });
            }
        }
        assertTrue(found.size() >= count, "expected " + count + " snapshots of " + BOARD + ", got " + found.size());
        return found;
    }

    private static BoardSnapshot parse(ConsumerRecord<String, String> record) {
        return JsonMapper.builder().build().readValue(record.value(), BoardSnapshot.class);
    }

    private static String recording() {
        try {
            return Files.readString(Path.of("../readers/src/test/resources/recordings/greenhouse-complyadvantage.json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
