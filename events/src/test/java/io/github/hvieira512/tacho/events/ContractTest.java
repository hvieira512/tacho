package io.github.hvieira512.tacho.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Checks the records against the JSON Schemas, using the sample messages in {@code schemas/samples/}. */
class ContractTest {

    // The schemas are the contract and live at the repository root, outside any module, because the Go poller
    // will read the same files. Maven runs tests from the module folder, so the root is one level up.
    private static final Path SCHEMAS = Path.of("../schemas").toAbsolutePath().normalize();
    private static final Path SAMPLES = SCHEMAS.resolve("samples");
    private static final Path INVALID_SAMPLES = SAMPLES.resolve("invalid");

    /** Each contract: the schema file name (without .json), which is also the prefix of its samples, and its record. */
    private static final Map<String, Class<?>> CONTRACTS = Map.ofEntries(
            Map.entry("board.snapshot.v1", BoardSnapshot.class),
            Map.entry("board.state.v1", BoardState.class),
            Map.entry("board.status.v1", BoardStatus.class),
            Map.entry("board.unreachable.v1", BoardEvent.Unreachable.class),
            Map.entry("board.recovered.v1", BoardEvent.Recovered.class),
            Map.entry("board.retired.v1", BoardEvent.Retired.class),
            Map.entry("job.posted.v1", JobPosted.class),
            Map.entry("job.discovered.v1", JobDiscovered.class),
            Map.entry("job.changed.v1", JobChanged.class),
            Map.entry("job.closed.v1", JobClosed.class),
            Map.entry("job.reopened.v1", JobReopened.class));

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    // The validator fetches nothing by default; let it read local files (the schemas $ref each other), never the network.
    private static final SchemaRegistry SCHEMA_REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12,
            registry -> registry.schemaLoader(loader -> loader.fetchRemoteResources().allow(iri -> iri.toString().startsWith("file:"))));

    static Stream<Path> validSamples() throws IOException {
        return jsonFilesIn(SAMPLES);
    }

    static Stream<Path> invalidSamples() throws IOException {
        return jsonFilesIn(INVALID_SAMPLES);
    }

    @ParameterizedTest
    @MethodSource("validSamples")
    void valid_sample_matches_its_schema_and_round_trips_through_its_record(Path sample) {
        String contract = contractOf(sample);
        JsonNode json = MAPPER.readTree(sample.toFile());

        assertEquals(List.of(), validate(contract, json));
        Object record = MAPPER.treeToValue(json, CONTRACTS.get(contract));
        assertEquals(json, MAPPER.valueToTree(record));
    }

    @ParameterizedTest
    @MethodSource("invalidSamples")
    void invalid_sample_is_rejected_by_its_schema(Path sample) {
        JsonNode json = MAPPER.readTree(sample.toFile());

        assertFalse(validate(contractOf(sample), json).isEmpty(), sample + " should not validate");
    }

    @ParameterizedTest
    @MethodSource("invalidSamplesRecordsCanSee")
    void invalid_sample_is_rejected_by_its_record(Path sample) {
        JsonNode json = MAPPER.readTree(sample.toFile());

        assertThrows(Exception.class, () -> MAPPER.treeToValue(json, CONTRACTS.get(contractOf(sample))), sample + " should not read");
    }

    // Records don't check these by design: type is not read back, sourceDate stays the site's text, a
    // missing before/after reads as null (see docs/decisions.md), and a snapshot with both jobs and sameAs is read
    // as whichever kind Jackson deduces (likewise jobs and reason); only the schema's oneOf rejects it.
    static Stream<Path> invalidSamplesRecordsCanSee() throws IOException {
        return invalidSamples().filter(s -> !s.getFileName().toString().matches(
                ".*\\.(wrong-type|posted-type|change-without-before|bad-source-date|full-and-unchanged|failed-with-jobs)\\.json"));
    }

    @Test
    void every_contract_has_a_valid_and_an_invalid_sample() throws IOException {
        for (String contract : CONTRACTS.keySet()) {
            assertTrue(validSamples().anyMatch(s -> contractOf(s).equals(contract)), "no valid sample for " + contract);
            assertTrue(invalidSamples().anyMatch(s -> contractOf(s).equals(contract)), "no invalid sample for " + contract);
        }
    }

    @Test
    void unknown_fields_from_a_newer_writer_are_accepted_and_ignored() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.posted.v1.json").toFile());
        json.put("addedLater", "anything");
        ((ObjectNode) json.get("facts")).put("salary", "40k");

        assertEquals(List.of(), validate("job.posted.v1", json));
        JobPosted event = MAPPER.treeToValue(json, JobPosted.class);
        assertEquals("Backend Engineer", event.facts().title());
    }

    @Test
    void a_missing_required_field_fails_when_read_not_later() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.posted.v1.json").toFile());
        json.remove("facts");

        assertThrows(Exception.class, () -> MAPPER.treeToValue(json, JobPosted.class));
    }

    @Test
    void a_state_written_before_closes_were_kept_reads_its_jobs_as_open_and_never_seen() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("board.state.v1.json").toFile());
        json.remove(List.of("companyId", "lastCompleteSnapshotId"));
        json.get("jobs").forEach(job -> ((ObjectNode) job).remove(List.of("status", "lastSeenAt", "firstMissingAt")));

        assertEquals(List.of(), validate("board.state.v1", json));
        BoardState state = MAPPER.treeToValue(json, BoardState.class);
        state.jobs().values().forEach(job -> {
            assertEquals(BoardState.KnownJob.Status.OPEN, job.status());
            assertEquals(null, job.lastSeenAt());
        });
        assertEquals(null, state.lastCompleteSnapshotId());
    }

    @Test
    void unknown_work_mode_reads_as_unknown() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.posted.v1.json").toFile());
        ((ObjectNode) json.get("facts")).put("workMode", "four-day-week");

        assertEquals(List.of(), validate("job.posted.v1", json));
        assertEquals(WorkMode.UNKNOWN, MAPPER.treeToValue(json, JobPosted.class).facts().workMode());
    }

    @Test
    void unknown_close_reason_and_fact_source_read_as_unknown() {
        ObjectNode closed = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.closed.v1.json").toFile());
        closed.put("reason", "company_closed");
        ObjectNode changed = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.changed.v1.json").toFile());
        ((ObjectNode) changed.get("changes").get("title")).put("source", "recruiter");

        assertEquals(List.of(), validate("job.closed.v1", closed));
        assertEquals(List.of(), validate("job.changed.v1", changed));
        assertEquals(CloseReason.UNKNOWN, MAPPER.treeToValue(closed, JobClosed.class).reason());
        assertEquals(FactSource.UNKNOWN, MAPPER.treeToValue(changed, JobChanged.class).changes().get("title").source());
    }

    @Test
    void a_fact_the_job_did_not_have_changes_from_null_and_is_written_back_as_null() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.changed.v1.json").toFile());
        ObjectNode salary = ((ObjectNode) json.get("changes")).putObject("salary");
        salary.putNull("before");
        salary.put("after", "40k-50k EUR");
        salary.put("source", "read");

        assertEquals(List.of(), validate("job.changed.v1", json));
        JobChanged event = MAPPER.treeToValue(json, JobChanged.class);
        assertEquals(null, event.changes().get("salary").before());
        assertEquals(json, MAPPER.valueToTree(event));
    }

    @Test
    void a_change_with_no_facts_fails_when_read() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.changed.v1.json").toFile());
        json.putObject("changes");

        assertThrows(Exception.class, () -> MAPPER.treeToValue(json, JobChanged.class));
    }

    @Test
    void snapshot_kind_is_told_apart_by_its_fields() {
        BoardSnapshot full = MAPPER.readValue(SAMPLES.resolve("board.snapshot.v1.full.json").toFile(), BoardSnapshot.class);
        BoardSnapshot unchanged = MAPPER.readValue(SAMPLES.resolve("board.snapshot.v1.unchanged.json").toFile(), BoardSnapshot.class);
        BoardSnapshot failed = MAPPER.readValue(SAMPLES.resolve("board.snapshot.v1.failed.json").toFile(), BoardSnapshot.class);

        assertInstanceOf(BoardSnapshot.Full.class, full);
        assertInstanceOf(BoardSnapshot.Unchanged.class, unchanged);
        assertInstanceOf(BoardSnapshot.Failed.class, failed);
    }

    private static List<Error> validate(String contract, JsonNode json) {
        Schema schema = SCHEMA_REGISTRY.getSchema(SchemaLocation.of(SCHEMAS.resolve(contract + ".json").toUri().toString()));
        // In 2020-12 "format" is only a note unless asked for; we want dates and links checked.
        return schema.validate(json, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
    }

    private static String contractOf(Path sample) {
        String name = sample.getFileName().toString();
        return CONTRACTS.keySet().stream()
                .filter(contract -> name.startsWith(contract + "."))
                .findFirst()
                .orElseThrow(() -> new AssertionError(sample + " doesn't start with a known contract name"));
    }

    private static Stream<Path> jsonFilesIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(f -> f.toString().endsWith(".json")).sorted().toList().stream();
        }
    }
}
