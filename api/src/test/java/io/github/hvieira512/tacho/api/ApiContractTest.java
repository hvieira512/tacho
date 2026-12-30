package io.github.hvieira512.tacho.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.math.BigInteger;
import java.net.URI;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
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
 * Calls the real endpoints, backed by a real PostgreSQL migrated with the real migrations, and checks the answer
 * against {@code openapi.yaml}: if the code and the file disagree, this fails.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiContractTest {

    private static final String API_PASSWORD = "api-test";
    // The contract lives at the repository root, shared with the web app; Maven runs tests from the module folder.
    private static final Path OPENAPI = Path.of("../openapi.yaml").toAbsolutePath().normalize();
    private static final String LIST_SCHEMA =
            "#/paths/~1api~1jobs/get/responses/200/content/application~1json/schema";
    private static final String DETAIL_SCHEMA =
            "#/paths/~1api~1jobs~1{jobId}/get/responses/200/content/application~1json/schema";
    private static final String PROFILE_SCHEMA =
            "#/paths/~1api~1profile/get/responses/200/content/application~1json/schema";
    private static final String PUSH_SUBSCRIPTION_SCHEMA =
            "#/paths/~1api~1push-subscription/post/requestBody/content/application~1json/schema";
    private static final String TODAY_SCHEMA =
            "#/paths/~1api~1today/get/responses/200/content/application~1json/schema";
    private static final String COMPANIES_SCHEMA =
            "#/paths/~1api~1companies/get/responses/200/content/application~1json/schema";
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static {
        POSTGRES.start();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of("projector_password", "projector-test", "poller_password", "poller-test", "api_password", API_PASSWORD, "alerts_password", "alerts-test"))
                .load()
                .migrate();
        // A copy of the seeded profile, put back before each test, since some tests save a new one.
        new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()))
                .update("create table public.seed_profile as select * from me.profile");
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
        owner.update("delete from read.job_event");
        owner.update("delete from me.profile");
        owner.update("delete from me.push_subscription");
        owner.update("insert into me.profile select * from public.seed_profile");
        insertJob("greenhouse:soficonv:1", "Backend Engineer", "{Porto,Lisboa}", "2026-12-01T09:00:00Z", "open");
        insertJob("greenhouse:riskified:2", "Data Engineer", "{}", "2026-12-20T09:00:00Z", "open");
        insertJob("greenhouse:soficonv:3", "Closed Role", "{Porto}", "2026-12-25T09:00:00Z", "closed");
        owner.update("update read.job set closed_at = '2026-12-28T10:00:00Z', version = 2 where job_id = 'greenhouse:soficonv:3'");
        // Inserted newest first, so the test sees the API sort them.
        insertEvent("greenhouse:soficonv:3", 2, "job.closed", "2026-12-28T10:00:00Z", "closed: vanished");
        insertEvent("greenhouse:soficonv:3", 1, "job.posted", "2026-12-25T09:00:00Z", "posted");
    }

    @Test
    void response_matches_openapi_yaml() throws Exception {
        JsonNode body = getJobs();

        // Job lists every field as required and allows no others, so this also checks the field set exactly.
        assertEquals(List.of(), validate(body, LIST_SCHEMA));
    }

    @Test
    void the_contract_rejects_a_field_it_does_not_list() throws Exception {
        JsonNode body = getJobs();
        ((ObjectNode) body.get(0)).put("status", "open");

        // Job reaches its fields through allOf, so it relies on unevaluatedProperties to refuse extra ones.
        assertEquals(1, validate(body, LIST_SCHEMA).size());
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
    void a_closed_job_with_its_timeline_matches_openapi_yaml() throws Exception {
        JsonNode body = getJob("greenhouse%3Asoficonv%3A3");

        assertEquals(List.of(), validate(body, DETAIL_SCHEMA));
        assertEquals("Closed Role", body.get("title").asString());
        assertEquals("Sofico", body.get("companyName").asString());
        assertEquals("closed", body.get("status").asString());
        assertEquals("2026-12-28T10:00:00Z", body.get("closedAt").asString());
        assertEquals(List.of("posted", "closed: vanished"),
                body.get("timeline").valueStream().map(entry -> entry.get("summary").asString()).toList());
        JsonNode closed = body.get("timeline").get(1);
        assertEquals("job.closed", closed.get("type").asString());
        assertEquals("2026-12-28T10:00:00Z", closed.get("at").asString());
        assertEquals(2, closed.get("version").asInt());
    }

    @Test
    void an_open_job_has_a_null_closed_at_and_matches_openapi_yaml() throws Exception {
        JsonNode body = getJob("greenhouse%3Asoficonv%3A1");

        assertEquals(List.of(), validate(body, DETAIL_SCHEMA));
        assertEquals("open", body.get("status").asString());
        assertTrue(body.get("closedAt").isNull());
        assertEquals(0, body.get("timeline").size());
    }

    @Test
    void the_id_may_be_sent_with_its_colons_raw() throws Exception {
        assertEquals(getJob("greenhouse%3Asoficonv%3A1"), getJob("greenhouse:soficonv:1"));
    }

    @Test
    void an_unknown_job_is_404() throws Exception {
        assertEquals(404, get("/api/jobs/greenhouse%3Asoficonv%3A999").statusCode());
    }

    @Test
    void the_api_role_cannot_write() {
        var api = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "tacho_api", API_PASSWORD));

        var refused = assertThrows(DataAccessException.class, () -> api.update("update read.job set title = 'x'"));
        // 42501 is PostgreSQL's insufficient_privilege: refused by the grants, not failing for some other reason.
        assertEquals("42501", ((SQLException) refused.getMostSpecificCause()).getSQLState());
    }

    @Test
    void the_profile_matches_openapi_yaml_and_starts_as_the_seed() throws Exception {
        JsonNode body = getJson("/api/profile");

        assertEquals(List.of(), validate(body, PROFILE_SCHEMA));
        assertEquals(1, body.get("version").asInt());
        assertTrue(strings(body.get("titleKeywords")).containsAll(List.of("engineer", "developer", "software")));
        assertTrue(strings(body.get("places")).containsAll(List.of("Portugal", "Remote")));
        assertEquals(List.of(), strings(body.get("mutedCompanyIds")));
        assertEquals("23:00", body.get("quietHours").get("start").asString());
        assertEquals("08:00", body.get("quietHours").get("end").asString());
        assertEquals(10, body.get("mergeWindowMinutes").asInt());
    }

    @Test
    void a_save_stores_the_profile_with_the_next_version() throws Exception {
        ObjectNode edit = (ObjectNode) getJson("/api/profile");
        edit.putArray("excludedKeywords").add("sales");
        ((ObjectNode) edit.get("quietHours")).put("start", "22:30");

        HttpResponse<String> saved = put("/api/profile", edit);

        assertEquals(200, saved.statusCode());
        JsonNode body = JSON.readTree(saved.body());
        assertEquals(List.of(), validate(body, PROFILE_SCHEMA));
        assertEquals(2, body.get("version").asInt());
        assertEquals(List.of("sales"), strings(body.get("excludedKeywords")));
        assertEquals("22:30", body.get("quietHours").get("start").asString());
        assertEquals(body, getJson("/api/profile"));
    }

    @Test
    void a_save_based_on_an_old_version_is_409_and_changes_nothing() throws Exception {
        ObjectNode edit = (ObjectNode) getJson("/api/profile");
        assertEquals(200, put("/api/profile", edit).statusCode());
        JsonNode afterFirstSave = getJson("/api/profile");

        edit.putArray("places").add("Madrid");
        assertEquals(409, put("/api/profile", edit).statusCode());

        assertEquals(afterFirstSave, getJson("/api/profile"));
    }

    @Test
    void a_profile_that_breaks_the_contract_is_400() throws Exception {
        ObjectNode unknownMode = (ObjectNode) getJson("/api/profile");
        unknownMode.putArray("workModes").add("everywhere");
        ObjectNode badTime = (ObjectNode) getJson("/api/profile");
        ((ObjectNode) badTime.get("quietHours")).put("end", "25:00");
        ObjectNode missingField = (ObjectNode) getJson("/api/profile");
        missingField.remove("places");
        ObjectNode blankItem = (ObjectNode) getJson("/api/profile");
        blankItem.putArray("titleKeywords").add(" ");
        ObjectNode tooMany = (ObjectNode) getJson("/api/profile");
        var places = tooMany.putArray("places");
        for (int i = 0; i <= 100; i++) {
            places.add("Place " + i);
        }

        assertEquals(400, put("/api/profile", unknownMode).statusCode());
        assertEquals(400, put("/api/profile", badTime).statusCode());
        assertEquals(400, put("/api/profile", missingField).statusCode());
        assertEquals(400, put("/api/profile", blankItem).statusCode());
        assertEquals(400, put("/api/profile", tooMany).statusCode());
        assertEquals(1, getJson("/api/profile").get("version").asInt());
    }

    @Test
    void match_true_lists_only_the_jobs_that_match_the_saved_profile() throws Exception {
        insertJob("greenhouse:soficonv:4", "Office Manager", "{Porto}", "2026-12-21T09:00:00Z", "open");
        assertEquals(3, getJobs().size());

        JsonNode matching = getJson("/api/jobs?match=true");

        assertEquals(List.of(), validate(matching, LIST_SCHEMA));
        // The Data Engineer names no place, which is unclear, not outside.
        assertEquals(List.of("greenhouse:riskified:2", "greenhouse:soficonv:1"), jobIds(matching));

        ObjectNode edit = (ObjectNode) getJson("/api/profile");
        edit.putArray("excludedKeywords").add("data");
        assertEquals(200, put("/api/profile", edit).statusCode());

        assertEquals(List.of("greenhouse:soficonv:1"), jobIds(getJson("/api/jobs?match=true")));
    }

    @Test
    void the_api_role_may_not_add_or_remove_profiles() {
        var api = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "tacho_api", API_PASSWORD));

        var deleteRefused = assertThrows(DataAccessException.class, () -> api.update("delete from me.profile"));
        var insertRefused = assertThrows(DataAccessException.class,
                () -> api.update("insert into me.profile select * from me.profile"));
        assertEquals("42501", ((SQLException) deleteRefused.getMostSpecificCause()).getSQLState());
        assertEquals("42501", ((SQLException) insertRefused.getMostSpecificCause()).getSQLState());
    }

    @Test
    void a_push_subscription_is_saved_once_per_endpoint() throws Exception {
        ObjectNode subscription = subscription("https://fcm.googleapis.com/fcm/send/abc");
        // What a browser sends, so the contract must accept it.
        assertEquals(List.of(), validate(subscription, PUSH_SUBSCRIPTION_SCHEMA));
        assertEquals(List.of(), validate(subscription("https://web.push.apple.com/abc"), PUSH_SUBSCRIPTION_SCHEMA));

        assertEquals(204, post("/api/push-subscription", subscription).statusCode());
        ((ObjectNode) subscription.get("keys")).put("auth", "BBBBBBBBBBBBBBBBBBBBBB");
        assertEquals(204, post("/api/push-subscription", subscription).statusCode());

        assertEquals(List.of(Map.of("endpoint", "https://fcm.googleapis.com/fcm/send/abc", "auth", "BBBBBBBBBBBBBBBBBBBBBB")),
                owner.queryForList("select endpoint, auth from me.push_subscription"));
    }

    @Test
    void a_push_subscription_that_breaks_the_contract_is_400() throws Exception {
        ObjectNode plainHttp = subscription("http://fcm.googleapis.com/fcm/send/abc");
        // Not a push service: the alerts program would post into whatever network the address points at.
        ObjectNode otherHost = subscription("https://192.168.1.1/fcm/send/abc");
        ObjectNode lookalike = subscription("https://fcm.googleapis.com.example.com/fcm/send/abc");
        ObjectNode shortKey = subscription("https://fcm.googleapis.com/fcm/send/abc");
        ((ObjectNode) shortKey.get("keys")).put("p256dh", "BAAA");
        ObjectNode noKeys = subscription("https://fcm.googleapis.com/fcm/send/abc");
        noKeys.remove("keys");
        ObjectNode port = subscription("https://fcm.googleapis.com:8443/fcm/send/abc");
        ObjectNode userInfo = subscription("https://someone@fcm.googleapis.com/fcm/send/abc");
        // The right length and prefix, but (0, 0) is not on the curve.
        ObjectNode offCurve = subscription("https://fcm.googleapis.com/fcm/send/abc");
        ((ObjectNode) offCurve.get("keys")).put("p256dh", "B" + "A".repeat(86));

        for (ObjectNode bad : List.of(plainHttp, otherHost, lookalike, shortKey, noKeys, port, userInfo)) {
            assertEquals(400, post("/api/push-subscription", bad).statusCode(), bad.toString());
            assertTrue(!validate(bad, PUSH_SUBSCRIPTION_SCHEMA).isEmpty(), bad.toString());
        }
        // A pattern can't check the curve; only the API does.
        assertEquals(400, post("/api/push-subscription", offCurve).statusCode());
        assertEquals(0, owner.queryForObject("select count(*) from me.push_subscription", Integer.class));
    }

    @Test
    void turning_alerts_off_deletes_the_subscription_and_is_idempotent() throws Exception {
        assertEquals(204, post("/api/push-subscription", subscription("https://fcm.googleapis.com/fcm/send/abc")).statusCode());
        String body = "{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/abc\"}";

        assertEquals(204, delete("/api/push-subscription", body).statusCode());
        assertEquals(204, delete("/api/push-subscription", body).statusCode());
        assertEquals(400, delete("/api/push-subscription", "{}").statusCode());

        assertEquals(0, owner.queryForObject("select count(*) from me.push_subscription", Integer.class));
    }

    private HttpResponse<String> delete(String path, String json) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .method("DELETE", HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** A real browser key: a P-256 point, uncompressed, base64url. */
    private static final String PHONE_KEY = phoneKey();

    private static String phoneKey() {
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var point = ((ECPublicKey) generator.generateKeyPair().getPublic()).getW();
            byte[] raw = new byte[65];
            raw[0] = 4;
            copy32(point.getAffineX(), raw, 1);
            copy32(point.getAffineY(), raw, 33);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void copy32(BigInteger n, byte[] into, int at) {
        byte[] bytes = n.toByteArray();
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, into, at + 32 - length, length);
    }

    /** As PushSubscription.toJSON() gives it. */
    private static ObjectNode subscription(String endpoint) {
        ObjectNode subscription = JSON.createObjectNode();
        subscription.put("endpoint", endpoint);
        subscription.putNull("expirationTime");
        subscription.putObject("keys").put("p256dh", PHONE_KEY).put("auth", "A".repeat(22));
        return subscription;
    }

    private HttpResponse<String> post(String path, JsonNode body) throws Exception {
        return post(path, JSON.writeValueAsString(body));
    }

    @Test
    void today_before_any_visit_lists_matching_jobs_events_newest_first_without_discovered() throws Exception {
        insertEvent("greenhouse:soficonv:1", 1, "job.discovered", "2026-12-26T09:00:00Z", "discovered");
        insertEvent("greenhouse:soficonv:1", 2, "job.changed", "2026-12-29T09:00:00Z", "title changed");
        insertEvent("greenhouse:riskified:2", 1, "job.posted", "2026-12-27T09:00:00Z", "posted");
        // Recorded last, for a job that doesn't match: the cursor still covers it.
        insertEvent("greenhouse:soficonv:3", 3, "job.reopened", "2026-12-28T12:00:00Z", "reopened");

        JsonNode body = getJson("/api/today");

        assertEquals(List.of(), validate(body, TODAY_SCHEMA));
        assertTrue(body.get("since").isNull());
        assertEquals(recordedAt("greenhouse:soficonv:3", 3), Instant.parse(body.get("until").asString()));
        assertEquals(List.of("title changed", "posted"),
                body.get("entries").valueStream().map(entry -> entry.get("summary").asString()).toList());
        JsonNode changed = body.get("entries").get(0);
        assertEquals("greenhouse:soficonv:1", changed.get("jobId").asString());
        assertEquals("Sofico", changed.get("companyName").asString());
        assertEquals("job.changed", changed.get("type").asString());
        assertEquals("2026-12-29T09:00:00Z", changed.get("at").asString());
    }

    @Test
    void seen_moves_today_past_what_was_shown_and_a_later_event_still_shows() throws Exception {
        insertEvent("greenhouse:riskified:2", 1, "job.posted", "2026-12-27T09:00:00Z", "posted");
        String until = getJson("/api/today").get("until").asString();
        // Written after the GET, before the POST, though detected earlier than anything shown: it must not be skipped.
        insertEvent("greenhouse:riskified:2", 2, "job.changed", "2026-12-20T09:00:00Z", "title changed");

        assertEquals(204, post("/api/today/seen", "{\"until\":\"" + until + "\"}").statusCode());

        JsonNode body = getJson("/api/today");
        assertEquals(List.of(), validate(body, TODAY_SCHEMA));
        assertEquals(until, body.get("since").asString());
        assertEquals(List.of("title changed"),
                body.get("entries").valueStream().map(entry -> entry.get("summary").asString()).toList());
    }

    @Test
    void seen_never_moves_back_nor_past_the_newest_event() throws Exception {
        Instant newest = owner.queryForObject("select max(recorded_at) from read.job_event", OffsetDateTime.class)
                .toInstant();

        assertEquals(204, post("/api/today/seen", "{\"until\":\"2999-01-01T00:00:00Z\"}").statusCode());
        assertEquals(newest, Instant.parse(getJson("/api/today").get("since").asString()));

        assertEquals(204, post("/api/today/seen", "{\"until\":\"2026-12-01T00:00:00Z\"}").statusCode());
        assertEquals(newest, Instant.parse(getJson("/api/today").get("since").asString()));
    }

    @Test
    void seen_does_not_change_the_profile_version() throws Exception {
        assertEquals(204, post("/api/today/seen", "{\"until\":\"2026-12-28T10:00:00Z\"}").statusCode());

        assertEquals(1, getJson("/api/profile").get("version").asInt());
    }

    @Test
    void seen_without_a_valid_until_is_400() throws Exception {
        assertEquals(400, post("/api/today/seen", "{}").statusCode());
        assertEquals(400, post("/api/today/seen", "{\"until\":\"yesterday\"}").statusCode());
        assertTrue(getJson("/api/today").get("since").isNull());
    }

    @Test
    void companies_list_the_watchlist_with_open_and_matching_counts_and_muted() throws Exception {
        insertJob("greenhouse:soficonv:4", "Office Manager", "{Porto}", "2026-12-21T09:00:00Z", "open");
        ObjectNode edit = (ObjectNode) getJson("/api/profile");
        edit.putArray("mutedCompanyIds").add("sofico");
        assertEquals(200, put("/api/profile", edit).statusCode());

        JsonNode body = getJson("/api/companies");

        assertEquals(List.of(), validate(body, COMPANIES_SCHEMA));
        assertEquals(List.of("ComplyAdvantage", "Indicium AI", "Riskified", "Sofico", "Wellhub"),
                body.valueStream().map(company -> company.get("name").asString()).toList());
        JsonNode sofico = body.get(3);
        assertEquals("sofico", sofico.get("id").asString());
        // Two open (the closed one doesn't count); only the Backend Engineer matches.
        assertEquals(2, sofico.get("openCount").asInt());
        assertEquals(1, sofico.get("matchingCount").asInt());
        assertTrue(sofico.get("muted").asBoolean());
        JsonNode wellhub = body.get(4);
        assertEquals(0, wellhub.get("openCount").asInt());
        assertEquals(false, wellhub.get("muted").asBoolean());
    }

    private static List<String> jobIds(JsonNode jobs) {
        return jobs.valueStream().map(job -> job.get("jobId").asString()).toList();
    }

    private static List<String> strings(JsonNode array) {
        return array.valueStream().map(JsonNode::asString).toList();
    }

    private HttpResponse<String> put(String path, JsonNode body) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode getJobs() throws Exception {
        return getJson("/api/jobs");
    }

    /** The id goes into the path exactly as given, so a test chooses whether its ':' are encoded. */
    private JsonNode getJob(String idInPath) throws Exception {
        return getJson("/api/jobs/" + idInPath);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode getJson(String path) throws Exception {
        HttpResponse<String> response = get(path);
        assertEquals(200, response.statusCode());
        assertEquals("application/json", response.headers().firstValue("Content-Type").orElseThrow());
        return JSON.readTree(response.body());
    }

    private static List<Error> validate(JsonNode body, String schemaPointer) {
        // The validator may read the local contract file, never the network. OpenAPI 3.1 schemas are JSON Schema 2020-12.
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaLoader(loader -> loader.fetchRemoteResources()
                        .allow(iri -> iri.toString().startsWith("file:"))));
        Schema schema = registry.getSchema(SchemaLocation.of(OPENAPI.toUri() + schemaPointer));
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

    private Instant recordedAt(String jobId, int version) {
        return owner.queryForObject("select recorded_at from read.job_event where job_id = ? and version = ?",
                OffsetDateTime.class, jobId, version).toInstant();
    }

    private void insertEvent(String jobId, int version, String type, String detectedAt, String summary) {
        owner.update("""
                insert into read.job_event (job_id, version, type, detected_at, summary)
                values (?, ?, ?, ?::timestamptz, ?)
                """,
                jobId, version, type, detectedAt, summary);
    }
}
