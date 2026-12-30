package io.github.hvieira512.tacho.detector;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.BoardState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.StreamsConfig;
import org.apache.kafka.streams.TestInputTopic;
import org.apache.kafka.streams.TestOutputTopic;
import org.apache.kafka.streams.TopologyTestDriver;
import org.apache.kafka.streams.errors.StreamsException;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.test.TestRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Runs the real topology against in-memory topics: no broker, no Spring. */
class DetectorTopologyTest {

    private static final Path SAMPLES = Path.of("../schemas/samples").toAbsolutePath().normalize();
    private static final String BOARD = "greenhouse:riskified";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private TopologyTestDriver driver;
    private TestInputTopic<String, byte[]> snapshots;
    private TestOutputTopic<String, byte[]> events;
    private TestOutputTopic<String, byte[]> deadLetters;
    private TestOutputTopic<String, byte[]> boardEvents;
    private TestOutputTopic<String, byte[]> boardStatus;

    @BeforeEach
    void startTopology() {
        StreamsBuilder builder = new StreamsBuilder();
        DetectorTopology.define(builder);
        Properties config = new Properties();
        config.put(StreamsConfig.APPLICATION_ID_CONFIG, "detector-test");
        config.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "unused:9092");
        config.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);
        driver = new TopologyTestDriver(builder.build(), config);

        snapshots = driver.createInputTopic(DetectorTopology.SNAPSHOTS, Serdes.String().serializer(), Serdes.ByteArray().serializer());
        events = driver.createOutputTopic(DetectorTopology.EVENTS, Serdes.String().deserializer(), Serdes.ByteArray().deserializer());
        deadLetters = driver.createOutputTopic(DetectorTopology.DEAD_LETTERS, Serdes.String().deserializer(), Serdes.ByteArray().deserializer());
        boardEvents = driver.createOutputTopic(DetectorTopology.BOARD_EVENTS, Serdes.String().deserializer(), Serdes.ByteArray().deserializer());
        boardStatus = driver.createOutputTopic(DetectorTopology.BOARD_STATUS, Serdes.String().deserializer(), Serdes.ByteArray().deserializer());
    }

    @AfterEach
    void closeTopology() {
        driver.close();
    }

    @Test
    void first_snapshot_discovers_each_job_keyed_by_job_and_remembers_the_board() throws IOException {
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));

        List<TestRecord<String, byte[]>> written = events.readRecordsToList();
        assertEquals(List.of("greenhouse:riskified:4253389005", "greenhouse:riskified:4253391120", "greenhouse:riskified:4253399871"),
                written.stream().map(TestRecord::key).toList());
        JsonNode first = MAPPER.readTree(written.getFirst().value());
        assertEquals("job.discovered", first.get("type").asString());
        assertEquals("riskified", first.get("companyId").asString());

        KeyValueStore<String, byte[]> states = driver.getKeyValueStore(DetectorTopology.STATES);
        BoardState state = MAPPER.readValue(states.get(BOARD), BoardState.class);
        assertEquals(3, state.jobIds().size());
        assertTrue(deadLetters.isEmpty());
    }

    @Test
    void a_new_job_on_a_later_snapshot_is_posted_and_unchanged_gives_nothing() throws IOException {
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));
        events.readRecordsToList();

        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.unchanged.json"));
        assertTrue(events.isEmpty());

        snapshots.pipeInput(BOARD, withExtraJob(sample("board.snapshot.v1.full.json"), "4300000001"));
        TestRecord<String, byte[]> posted = events.readRecord();
        assertEquals("greenhouse:riskified:4300000001", posted.key());
        assertEquals("job.posted", MAPPER.readTree(posted.value()).get("type").asString());
        assertTrue(events.isEmpty());
    }

    @Test
    void a_changed_title_on_a_later_snapshot_is_written_as_job_changed() throws IOException {
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));
        events.readRecordsToList();

        ObjectNode renamed = (ObjectNode) MAPPER.readTree(sample("board.snapshot.v1.full.json"));
        renamed.put("snapshotId", "a1b2c3d4-0000-4000-8000-000000000003");
        ((ObjectNode) renamed.get("jobs").get(0).get("facts")).put("title", "Senior Backend Engineer");
        snapshots.pipeInput(BOARD, MAPPER.writeValueAsBytes(renamed));

        TestRecord<String, byte[]> changed = events.readRecord();
        assertEquals("greenhouse:riskified:4253389005", changed.key());
        JsonNode event = MAPPER.readTree(changed.value());
        assertEquals("job.changed", event.get("type").asString());
        assertEquals(2, event.get("version").asInt());
        assertEquals("Senior Backend Engineer", event.get("changes").get("title").get("after").asString());
        assertEquals("feed", event.get("changes").get("title").get("source").asString());
        assertTrue(events.isEmpty());
    }

    @Test
    void a_job_gone_for_an_hour_of_complete_checks_is_closed_and_reopened_when_it_returns() throws IOException {
        Instant start = Instant.parse(MAPPER.readTree(sample("board.snapshot.v1.full.json")).get("takenAt").asString());
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));
        events.readRecordsToList();

        snapshots.pipeInput(BOARD, withoutFirstJob("s10", start.plus(Duration.ofMinutes(10))));
        assertTrue(events.isEmpty());
        snapshots.pipeInput(BOARD, withoutFirstJob("s70", start.plus(Duration.ofMinutes(70))));

        TestRecord<String, byte[]> closed = events.readRecord();
        assertEquals("greenhouse:riskified:4253389005", closed.key());
        JsonNode close = MAPPER.readTree(closed.value());
        assertEquals("job.closed", close.get("type").asString());
        assertEquals("vanished", close.get("reason").asString());
        assertEquals(2, close.get("version").asInt());
        assertTrue(events.isEmpty());

        ObjectNode back = (ObjectNode) MAPPER.readTree(sample("board.snapshot.v1.full.json"));
        back.put("snapshotId", "s80");
        back.put("takenAt", start.plus(Duration.ofMinutes(80)).toString());
        snapshots.pipeInput(BOARD, MAPPER.writeValueAsBytes(back));

        JsonNode reopened = MAPPER.readTree(events.readRecord().value());
        assertEquals("job.reopened", reopened.get("type").asString());
        assertEquals(3, reopened.get("version").asInt());
        assertEquals("4253389005", reopened.get("facts").get("siteJobId").asString());
        assertTrue(events.isEmpty());
    }

    @Test
    void three_failed_checks_make_the_board_unreachable_and_the_next_answer_recovers_it_with_the_status_kept_per_board()
            throws IOException {
        Instant start = Instant.parse(MAPPER.readTree(sample("board.snapshot.v1.full.json")).get("takenAt").asString());
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));
        events.readRecordsToList();
        for (int minute = 10; minute <= 30; minute += 10) {
            snapshots.pipeInput(BOARD, failed("f" + minute, start.plus(Duration.ofMinutes(minute))));
        }

        TestRecord<String, byte[]> unreachable = boardEvents.readRecord();
        assertEquals(BOARD, unreachable.key());
        JsonNode down = MAPPER.readTree(unreachable.value());
        assertEquals("board.unreachable", down.get("type").asString());
        assertEquals(start.plus(Duration.ofMinutes(10)).toString(), down.get("since").asString());
        JsonNode status = MAPPER.readTree(boardStatus.readKeyValuesToMap().get(BOARD));
        assertEquals(start.toString(), status.get("lastGoodCheckAt").asString());
        assertEquals(start.plus(Duration.ofMinutes(10)).toString(), status.get("unreachableSince").asString());

        ObjectNode answered = (ObjectNode) MAPPER.readTree(sample("board.snapshot.v1.unchanged.json"));
        answered.put("takenAt", start.plus(Duration.ofMinutes(40)).toString());
        snapshots.pipeInput(BOARD, MAPPER.writeValueAsBytes(answered));

        assertEquals("board.recovered", MAPPER.readTree(boardEvents.readRecord().value()).get("type").asString());
        assertTrue(boardEvents.isEmpty());
        // Read as the compacted topic will keep it: the newest status per board.
        status = MAPPER.readTree(boardStatus.readKeyValuesToMap().get(BOARD));
        assertEquals(start.plus(Duration.ofMinutes(40)).toString(), status.get("lastGoodCheckAt").asString());
        assertFalse(status.has("unreachableSince"));
        assertTrue(events.isEmpty());
        assertTrue(deadLetters.isEmpty());
    }

    @Test
    void an_unreadable_snapshot_goes_to_the_dead_letter_topic_and_the_next_one_is_still_read() throws IOException {
        byte[] garbage = "<html>not a snapshot</html>".getBytes(StandardCharsets.UTF_8);

        snapshots.pipeInput(BOARD, garbage);
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.full.json"));

        TestRecord<String, byte[]> dead = deadLetters.readRecord();
        assertEquals(BOARD, dead.key());
        assertArrayEquals(garbage, dead.value());
        assertNotNull(dead.headers().lastHeader(DetectorTopology.ERROR_HEADER));
        assertEquals(3, events.readRecordsToList().size());
    }

    @Test
    void an_empty_message_goes_to_the_dead_letter_topic() {
        snapshots.pipeInput(BOARD, (byte[]) null);

        assertEquals(BOARD, deadLetters.readRecord().key());
    }

    @Test
    void a_snapshot_keyed_by_another_board_goes_to_the_dead_letter_topic() throws IOException {
        snapshots.pipeInput("greenhouse:other", sample("board.snapshot.v1.full.json"));

        TestRecord<String, byte[]> dead = deadLetters.readRecord();
        assertTrue(new String(dead.headers().lastHeader(DetectorTopology.ERROR_HEADER).value(), StandardCharsets.UTF_8)
                .contains("not the snapshot's boardId"));
        assertTrue(events.isEmpty());
    }

    @Test
    void a_stored_state_that_cannot_be_read_stops_the_detector_instead_of_dead_lettering() throws IOException {
        driver.<String, byte[]>getKeyValueStore(DetectorTopology.STATES).put(BOARD, "{broken".getBytes(StandardCharsets.UTF_8));
        byte[] snapshot = sample("board.snapshot.v1.full.json");

        assertThrows(StreamsException.class, () -> snapshots.pipeInput(BOARD, snapshot));
        assertTrue(deadLetters.isEmpty());
    }

    @Test
    void a_snapshot_the_rule_rejects_goes_to_the_dead_letter_topic() throws IOException {
        // A first check that is only an "unchanged" marker can't say which jobs exist.
        snapshots.pipeInput(BOARD, sample("board.snapshot.v1.unchanged.json"));

        assertEquals(BOARD, deadLetters.readRecord().key());
        assertTrue(events.isEmpty());
        assertEquals(null, driver.getKeyValueStore(DetectorTopology.STATES).get(BOARD));
    }

    private static byte[] sample(String name) throws IOException {
        return Files.readAllBytes(SAMPLES.resolve(name));
    }

    private static byte[] failed(String snapshotId, Instant takenAt) throws IOException {
        ObjectNode json = (ObjectNode) MAPPER.readTree(sample("board.snapshot.v1.failed.json"));
        json.put("snapshotId", snapshotId);
        json.put("takenAt", takenAt.toString());
        return MAPPER.writeValueAsBytes(json);
    }

    private static byte[] withoutFirstJob(String snapshotId, Instant takenAt) throws IOException {
        ObjectNode json = (ObjectNode) MAPPER.readTree(sample("board.snapshot.v1.full.json"));
        json.put("snapshotId", snapshotId);
        json.put("takenAt", takenAt.toString());
        ((ArrayNode) json.get("jobs")).remove(0);
        return MAPPER.writeValueAsBytes(json);
    }

    private static byte[] withExtraJob(byte[] snapshot, String siteJobId) {
        ObjectNode json = (ObjectNode) MAPPER.readTree(snapshot);
        json.put("snapshotId", "a1b2c3d4-0000-4000-8000-000000000002");
        ArrayNode jobs = (ArrayNode) json.get("jobs");
        ObjectNode extra = (ObjectNode) jobs.get(0).deepCopy();
        ((ObjectNode) extra.get("facts")).put("siteJobId", siteJobId);
        jobs.add(extra);
        return MAPPER.writeValueAsBytes(json);
    }
}
