package io.github.hvieira512.tacho.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Calls the real endpoint, backed by a real PostgreSQL migrated with the real migrations, and checks the answer
 * against {@code openapi.yaml}: if the code and the file disagree, this fails.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class JobsContractTest {

    private static final String API_PASSWORD = "api-test";
    // The contract lives at the repository root, shared with the web app; Maven runs tests from the module folder.
    private static final Path OPENAPI = Path.of("../openapi.yaml").toAbsolutePath().normalize();
    private static final String RESPONSE_SCHEMA =
            "#/paths/~1api~1jobs/get/responses/200/content/application~1json/schema";
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static {
        POSTGRES.start();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of("projector_password", "projector-test", "poller_password", "poller-test", "api_password", API_PASSWORD))
                .load()
                .migrate();
    }

    // The API connects as tacho_api, so the test also proves the role's grants are enough.
    @DynamicPropertySource
    static void connectAsTheApi(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "tacho_api");
        registry.add("spring.datasource.password", () -> API_PASSWORD);
    }

    // The test writes as the owner: tacho_api can't.
    private final JdbcTemplate owner = new JdbcTemplate(
            new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

    @LocalServerPort
    int port;

    @BeforeEach
    void seed() {
        owner.update("delete from read.job");
        insertJob("greenhouse:soficonv:1", "Backend Engineer", "{Porto,Lisboa}", "2026-12-01T09:00:00Z", "open");
        insertJob("greenhouse:riskified:2", "Data Engineer", "{}", "2026-12-20T09:00:00Z", "open");
        insertJob("greenhouse:soficonv:3", "Closed Role", "{Porto}", "2026-12-25T09:00:00Z", "closed");
    }

    @Test
    void response_matches_openapi_yaml() throws Exception {
        JsonNode body = getJobs();

        // Job lists every field as required and allows no others, so this also checks the field set exactly.
        assertEquals(List.of(), validate(body));
    }

    @Test
    void the_contract_rejects_a_field_it_does_not_list() throws Exception {
        JsonNode body = getJobs();
        ((ObjectNode) body.get(0)).put("status", "open");

        // Job reaches its fields through allOf, so it relies on unevaluatedProperties to refuse extra ones.
        assertEquals(1, validate(body).size());
    }

    @Test
    void lists_open_jobs_newest_first_with_their_company() throws Exception {
        JsonNode body = getJobs();

        assertEquals(List.of("greenhouse:riskified:2", "greenhouse:soficonv:1"),
                body.valueStream().map(job -> job.get("jobId").asString()).toList());
        JsonNode sofico = body.get(1);
        assertEquals("Sofico", sofico.get("companyName").asString());
        assertEquals(List.of("Porto", "Lisboa"), sofico.get("locations").valueStream().map(JsonNode::asString).toList());
        assertEquals("2026-12-01T09:00:00Z", sofico.get("postedAt").asString());
    }

    @Test
    void the_api_role_cannot_write() {
        var api = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "tacho_api", API_PASSWORD));

        var refused = assertThrows(DataAccessException.class, () -> api.update("update read.job set title = 'x'"));
        // 42501 is PostgreSQL's insufficient_privilege: refused by the grants, not failing for some other reason.
        assertEquals("42501", ((SQLException) refused.getMostSpecificCause()).getSQLState());
    }

    private JsonNode getJobs() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/jobs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
        return JSON.readTree(response.body());
    }

    private static List<Error> validate(JsonNode body) {
        // The validator may read the local contract file, never the network. OpenAPI 3.1 schemas are JSON Schema 2020-12.
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources()
                        .allow(iri -> iri.toString().startsWith("file:"))));
        Schema schema = registry.getSchema(SchemaLocation.of(OPENAPI.toUri() + RESPONSE_SCHEMA));
        // Formats (date-time, uri) are only notes by default in 2020-12; the contract means them, so check them.
        return schema.validate(body, context -> context.executionConfig(config -> config.formatAssertionsEnabled(true)));
    }

    private void insertJob(String jobId, String title, String locations, String postedAt, String status) {
        String boardId = jobId.substring(0, jobId.lastIndexOf(':'));
        owner.update("""
                insert into read.job (job_id, board_id, company_id, title, url, locations, work_mode, posted_at,
                                      first_seen_at, origin, status, version)
                select ?, b.id, b.company_id, ?, 'https://example.com/' || ?, ?::text[], 'hybrid', ?::timestamptz,
                       ?::timestamptz, 'posted', ?, 1
                from ref.board b where b.id = ?
                """, jobId, title, jobId, locations, postedAt, postedAt, status, boardId);
    }
}
