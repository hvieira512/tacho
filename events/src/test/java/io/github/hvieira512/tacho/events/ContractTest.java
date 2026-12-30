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
    private static final Map<String, Class<?>> CONTRACTS = Map.of(
            "board.snapshot.v1", BoardSnapshot.class,
            "board.state.v1", BoardState.class,
            "job.posted.v1", JobPosted.class,
            "job.discovered.v1", JobDiscovered.class);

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
    void unknown_work_mode_reads_as_unknown() {
        ObjectNode json = (ObjectNode) MAPPER.readTree(SAMPLES.resolve("job.posted.v1.json").toFile());
        ((ObjectNode) json.get("facts")).put("workMode", "four-day-week");

        assertEquals(List.of(), validate("job.posted.v1", json));
        assertEquals(WorkMode.UNKNOWN, MAPPER.treeToValue(json, JobPosted.class).facts().workMode());
    }

    @Test
    void snapshot_kind_is_told_apart_by_its_fields() {
        BoardSnapshot full = MAPPER.readValue(SAMPLES.resolve("board.snapshot.v1.full.json").toFile(), BoardSnapshot.class);
        BoardSnapshot unchanged = MAPPER.readValue(SAMPLES.resolve("board.snapshot.v1.unchanged.json").toFile(), BoardSnapshot.class);

        assertInstanceOf(BoardSnapshot.Full.class, full);
        assertInstanceOf(BoardSnapshot.Unchanged.class, unchanged);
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
