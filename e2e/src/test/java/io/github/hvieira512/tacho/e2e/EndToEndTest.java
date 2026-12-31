package io.github.hvieira512.tacho.e2e;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.alerts.AlertsApplication;
import io.github.hvieira512.tacho.api.ApiApplication;
import io.github.hvieira512.tacho.detector.DetectorApplication;
import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.poller.PollerApplication;
import io.github.hvieira512.tacho.projector.ProjectorApplication;
import io.github.hvieira512.tacho.readers.FakeGreenhouse;
import io.github.hvieira512.tacho.readers.FeedReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The whole of milestone 1 at once: poller, detector, projector and API, each its own Spring application as in
 * production, against a real Kafka and PostgreSQL. Only Greenhouse is fake. A job added to the board must reach
 * {@code GET /api/jobs}, and the test measures the pipeline: from the board's answer with the new job to the API
 * listing it. The 15-minute gate is the poll interval plus its jitter plus this measured time.
 *
 * <p>Milestone 2's gate is here too: a rebuild from {@code job.events} alone matches the live tables. And milestone
 * 3's chain: a matching job on the board ends as one encrypted push at a fake push service, through the alerts program.
 */
class EndToEndTest {

    private static final Duration POLL_INTERVAL = Duration.ofSeconds(2);
    // Generous on purpose: a slow CI runner must not fail the gate; the printed time is what gets reported.
    private static final Duration BOUND = Duration.ofSeconds(60);
    private static final String BOARD = "greenhouse:complyadvantage";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    private static final MockWebServer GREENHOUSE = new MockWebServer();

    /** The fake board's jobs; every board answers with the same list. */
    private static final List<Map<String, Object>> JOBS = new CopyOnWriteArrayList<>();
    /** When the board first answered with the new job in its list, i.e. when a poller read could pick it up. */
    private static final AtomicLong FIRST_SERVED_NEW_JOB = new AtomicLong();
    private static final long NEW_JOB_ID = 4000000002L;
    /** The profile's only title keyword. No other test's job has it, so only this test's job alerts. */
    private static final String ALERT_KEYWORD = "kotlin";
    private static final Duration MERGE_WINDOW = Duration.ofMinutes(1);
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static FakePushService pushService;
    private static final KeyPair VAPID = FakePushService.p256();
    private static final String VAPID_PUBLIC_KEY = B64.encodeToString(FakePushService.uncompressed((ECPublicKey) VAPID.getPublic()));
    /** Partitions of job.events, as compose's topics job makes them. */
    private static final int JOB_EVENTS_PARTITIONS = 6;

    private static final List<ConfigurableApplicationContext> APPS = new ArrayList<>();
    private static String api;
    private static Thread projector;
    private static Thread alerts;
    /** Why the projector's thread ended, if it did; checked while waiting, so a crash fails fast and says why. */
    private static final AtomicReference<Throwable> PROJECTOR_FAILED = new AtomicReference<>();

    @BeforeAll
    static void startEverything() throws Exception {
        // First: the alerts program's HTTP client takes the JVM's proxy and TLS defaults when it is built.
        pushService = new FakePushService();
        Startables.deepStart(KAFKA, POSTGRES).join();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of(
                        "poller_password", "poller-e2e", "projector_password", "projector-e2e", "api_password", "api-e2e", "alerts_password", "alerts-e2e"))
                .load()
                .migrate();
        createTopicsAsComposeDoes();

        JOBS.add(job(4000000001L, "Backend Engineer"));
        GREENHOUSE.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getUrl().encodedPath().equals("/robots.txt")) {
                    return new MockResponse.Builder().code(404).build();
                }
                List<Map<String, Object>> jobs = List.copyOf(JOBS);
                if (jobs.stream().anyMatch(j -> j.get("id").equals(NEW_JOB_ID))) {
                    FIRST_SERVED_NEW_JOB.compareAndSet(0, System.nanoTime());
                }
                return new MockResponse.Builder()
                        .addHeader("Content-Type", "application/json")
                        .body(JSON.writeValueAsString(Map.of("jobs", jobs, "meta", Map.of("total", jobs.size()))))
                        .build();
            }
        });
        GREENHOUSE.start();

        String postgres = POSTGRES.getJdbcUrl();
        String kafka = KAFKA.getBootstrapServers();
        // Each program gets only its own settings, as in production. The test classpath holds all four, so the
        // ones without a web server or a database say so instead of picking those up from a neighbour's jars.
        APPS.add(new SpringApplicationBuilder(DetectorApplication.class).run(
                "--spring.main.web-application-type=none",
                "--spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "--spring.kafka.bootstrap-servers=" + kafka,
                "--spring.kafka.streams.state-dir=" + Files.createTempDirectory("detector-state")));
        APPS.add(new SpringApplicationBuilder(ApiApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + postgres,
                "--spring.datasource.username=tacho_api",
                "--spring.datasource.password=api-e2e"));
        api = "http://127.0.0.1:" + ((WebServerApplicationContext) APPS.getLast()).getWebServer().getPort();
        // The projector's main runs its poll loop on the calling thread, so it gets a thread of its own.
        projector = new Thread(() -> ProjectorApplication.main(new String[] {
                "--spring.main.web-application-type=none",
                "--spring.datasource.url=" + postgres,
                "--spring.datasource.username=tacho_projector",
                "--spring.datasource.password=projector-e2e",
                "--kafka.bootstrap-servers=" + kafka}), "projector");
        projector.setDaemon(true);
        projector.setUncaughtExceptionHandler((thread, e) -> PROJECTOR_FAILED.set(e));
        projector.start();
        // Settings and the phone, through the API as the web app does them, before any job is on the board.
        alertOnlyOnTheKeyword();
        post("/api/push-subscription", pushService.subscription("e2e-phone"));
        alerts = new Thread(() -> AlertsApplication.main(new String[] {
                "--spring.main.web-application-type=none",
                "--spring.datasource.url=" + postgres,
                "--spring.datasource.username=tacho_alerts",
                "--spring.datasource.password=alerts-e2e",
                "--kafka.bootstrap-servers=" + kafka,
                "--vapid.public-key=" + VAPID_PUBLIC_KEY,
                "--vapid.private-key=" + B64.encodeToString(VAPID.getPrivate().getEncoded()),
                "--tacho.alerts.send-every=PT1S"}), "alerts");
        alerts.setDaemon(true);
        alerts.start();
        // Its first start begins at the newest event of every partition, so it must be running before the poller.
        awaitCount("select count(*) from me.alert_offset", JOB_EVENTS_PARTITIONS, BOUND);
        APPS.add(new SpringApplicationBuilder(PollerApplication.class, FakeBoard.class).run(
                "--spring.main.web-application-type=none",
                "--spring.main.allow-bean-definition-overriding=true",
                "--spring.datasource.url=" + postgres,
                "--spring.datasource.password=poller-e2e",
                "--spring.kafka.bootstrap-servers=" + kafka,
                "--tacho.poller.interval=" + POLL_INTERVAL,
                "--tacho.poller.max-jitter=PT0S"));
    }

    @AfterAll
    static void stopEverything() throws Exception {
        // First, so the JVM-wide proxy and TLS defaults are put back even if a later step fails.
        if (pushService != null) pushService.close();
        try {
            APPS.reversed().forEach(ConfigurableApplicationContext::close);
        } finally {
            // Interrupting its poll ends the loop, and main then closes the program's context.
            for (Thread thread : new Thread[] {projector, alerts}) {
                if (thread != null) {
                    thread.interrupt();
                    thread.join(Duration.ofSeconds(10));
                }
            }
            GREENHOUSE.close();
        }
    }

    @Test
    void aNewJobOnTheBoardReachesTheApiInTime() throws Exception {
        // The first check is the baseline: its jobs are discovered, and the API lists them.
        awaitApi(jobs -> jobs.contains(BOARD + ":4000000001"), Duration.ofSeconds(120));

        long added = System.nanoTime();
        JOBS.add(job(NEW_JOB_ID, "Platform Engineer"));
        awaitApi(jobs -> jobs.contains(BOARD + ":" + NEW_JOB_ID), BOUND);
        long seen = System.nanoTime();

        long total = Duration.ofNanos(seen - added).toMillis();
        long pipeline = Duration.ofNanos(seen - FIRST_SERVED_NEW_JOB.get()).toMillis();
        System.out.printf(
                "E2E: added to board -> in GET /api/jobs: %d ms (board read -> API, the snapshot-to-API time: %d ms)%n",
                total, pipeline);
    }

    @Test
    void aRebuildFromEventsMatchesTheLiveTables() throws Exception {
        // Posted through the whole chain: on the board, read by the poller, detected, projected.
        long id = 4000000003L;
        String jobId = BOARD + ":" + id;
        awaitApi(jobs -> jobs.contains(BOARD + ":4000000001"), Duration.ofSeconds(120));
        JOBS.add(job(id, "Data Engineer"));
        awaitApi(jobs -> jobs.contains(jobId), BOUND);

        // The detector on this branch only posts and discovers; changing and closing arrive with its next PRs.
        // Until then these three go straight onto job.events, shaped as the detector will send them.
        String company;
        try (var db = owner()) {
            var query = db.prepareStatement("select company_id from read.job where job_id = ?");
            query.setString(1, jobId);
            var rs = query.executeQuery();
            rs.next();
            company = rs.getString(1);
        }
        Instant t = Instant.parse("2026-12-30T12:00:00Z");
        publish(
                new JobChanged("e2e-changed", jobId, BOARD, company, "e2e-2", 2, t,
                        Map.of("title", new JobChanged.Change("Data Engineer", "Senior Data Engineer", FactSource.FEED))),
                new JobClosed("e2e-closed", jobId, BOARD, company, "e2e-3", 3, t.plusSeconds(7200),
                        CloseReason.VANISHED, t.plusSeconds(3600), t.plusSeconds(7200)),
                new JobReopened("e2e-reopened", jobId, BOARD, company, "e2e-4", 4, t.plusSeconds(10800), null,
                        new JobFacts(String.valueOf(id), "Senior Data Engineer", "https://example.com/jobs/" + id,
                                List.of("Lisbon, Portugal"), WorkMode.UNKNOWN, "sha256:00")));
        awaitTimeline(jobId, 4);

        rebuild(); // throws, listing every row that differs, unless the rebuild matches

        // And the check can fail: a live row the events don't explain is reported, by job id.
        try (var db = owner()) {
            var edit = db.prepareStatement("update read.job set title = 'edited by hand' where job_id = ?");
            edit.setString(1, jobId);
            edit.executeUpdate();
        }
        var mismatch = assertThrows(IllegalStateException.class, EndToEndTest::rebuild);
        assertTrue(mismatch.getMessage().contains("edited by hand"), mismatch.getMessage());
    }

    @Test
    void aMatchingJobOnTheBoardEndsAsOnePushOnThePhone() throws Exception {
        long matching = 4000000004L;
        long other = 4000000005L;
        // Every fake board answers with the same list, so the job is new on every Greenhouse board; each must have had
        // its first check, or there the job would only be discovered, which never alerts.
        long boards = count("select count(*) from ref.board where system = 'greenhouse' and status = 'active'");
        awaitCount("select count(*) from read.job where job_id like '%:4000000001'", boards, Duration.ofSeconds(120));
        int before = pushService.requests.size();

        long added = System.nanoTime();
        // Both in the same board answer: one fits the profile, the other doesn't.
        JOBS.addAll(List.of(job(matching, "Kotlin Engineer"), job(other, "Office Manager")));
        RecordedRequest push = awaitPush(before, BOUND.plus(MERGE_WINDOW));
        long pushed = System.nanoTime();
        System.out.printf("E2E M3: added to board -> push at the push service: %d ms (a merge window of %d s included)%n",
                Duration.ofNanos(pushed - added).toMillis(), MERGE_WINDOW.toSeconds());
        // The other job went through the whole chain too, so its silence means something.
        awaitApi(jobs -> jobs.contains(BOARD + ":" + other), BOUND);

        assertEquals("POST", push.getMethod());
        assertEquals("/fcm/send/e2e-phone", push.getUrl().encodedPath());
        assertEquals("aes128gcm", push.getHeaders().get("Content-Encoding"));
        assertVapid(push.getHeaders().get("Authorization"));
        // Posted on every board at once: one push counts them.
        assertEquals(boards, count("select count(*) from read.job_event where type = 'job.posted' and job_id like '%:" + matching + "'"));
        JsonNode payload = JSON.readTree(pushService.decrypt(push.getBody().toByteArray()));
        assertEquals(boards + " new matching jobs", payload.get("title").asString());
        assertEquals("Newest: Kotlin Engineer", payload.get("body").asString());
        assertEquals("/", payload.get("url").asString());

        // The projector has passed the other job's events (the API lists it); once the alerts have too, its silence
        // is a decision, not a delay.
        awaitCount("""
                select count(*) from read.consumer_offset p join me.alert_offset a using (topic, partition)
                where p.topic = 'job.events' and a.next_offset < p.next_offset""", 0, BOUND);
        assertEquals(boards, count("select count(*) from me.alert_sent"));
        assertEquals(0, count("select count(*) from me.alert_pending"));
        // And the same push doesn't come again within another whole merge window.
        Thread.sleep(MERGE_WINDOW.plusSeconds(5));
        assertEquals(List.of(push), pushService.requests.stream()
                .skip(before).filter(r -> !r.getMethod().equals("CONNECT")).toList());
        assertEquals(boards, count("select count(*) from me.alert_sent"));
        assertEquals(boards, count("select count(*) from me.alert_sent where job_id like '%:" + matching + "'"));
        assertEquals(0, count("select count(*) from me.alert_pending"));
    }

    /** VAPID: a JWT for the push service's origin, signed with Tacho's key, followed by that key's public half. */
    private static void assertVapid(String authorization) throws Exception {
        assertTrue(authorization.startsWith("vapid t=") && authorization.endsWith(", k=" + VAPID_PUBLIC_KEY), authorization);
        String[] jwt = authorization.substring("vapid t=".length(), authorization.indexOf(',')).split("\\.");
        JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(jwt[1]));
        assertEquals("https://" + FakePushService.HOST, claims.get("aud").asString());
        // ES256 signs r and s side by side, which the JDK calls the P1363 format.
        var verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(VAPID.getPublic());
        verifier.update((jwt[0] + "." + jwt[1]).getBytes(US_ASCII));
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(jwt[2])), "VAPID signature");
    }

    /** The first push after {@code before} requests, failing fast if the alerts program stopped. */
    private static RecordedRequest awaitPush(int before, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!alerts.isAlive()) {
                throw new AssertionError("the alerts program stopped; its log says why");
            }
            var push = pushService.requests.stream().skip(before).filter(r -> r.getMethod().equals("POST")).findFirst();
            if (push.isPresent()) {
                return push.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no push within " + timeout);
    }

    /**
     * The profile the web app's Settings would save: only {@link #ALERT_KEYWORD} in titles, a one-minute merge window,
     * and no quiet hours (start equal to end), so the push never depends on the hour the test runs at.
     */
    private static void alertOnlyOnTheKeyword() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        var profile = (ObjectNode) JSON.readTree(http.send(
                HttpRequest.newBuilder(URI.create(api + "/api/profile")).build(), HttpResponse.BodyHandlers.ofString()).body());
        profile.putArray("titleKeywords").add(ALERT_KEYWORD);
        profile.putObject("quietHours").put("start", "00:00").put("end", "00:00");
        profile.put("mergeWindowMinutes", MERGE_WINDOW.toMinutes());
        var response = http.send(HttpRequest.newBuilder(URI.create(api + "/api/profile"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(profile.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
    }

    private static void post(String path, String json) throws Exception {
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(api + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(204, response.statusCode(), response.body());
    }

    private static long count(String sql) throws Exception {
        try (var db = owner()) {
            var rs = db.createStatement().executeQuery(sql);
            rs.next();
            return rs.getLong(1);
        }
    }

    private static void awaitCount(String sql, long expected, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (count(sql) != expected) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(sql + " did not reach " + expected + " within " + timeout);
            }
            Thread.sleep(100);
        }
    }

    /** The projector started as {@code java -jar projector.jar rebuild} would be, as its own Spring application. */
    private static void rebuild() {
        ProjectorApplication.main(new String[] {
                "rebuild",
                "--spring.main.web-application-type=none",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=tacho_projector",
                "--spring.datasource.password=projector-e2e",
                "--kafka.bootstrap-servers=" + KAFKA.getBootstrapServers()});
    }

    private static Connection owner() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void publish(JobEvent... events) throws Exception {
        try (var producer = new KafkaProducer<String, String>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            for (JobEvent event : events) {
                producer.send(new ProducerRecord<>("job.events", event.jobId(), JSON.writeValueAsString(event))).get();
            }
        }
    }

    /** Waits until GET /api/jobs/{jobId} shows this many timeline entries, i.e. the live projector applied them. */
    private static void awaitTimeline(String jobId, int entries) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(api + "/api/jobs/" + jobId)).build();
        long deadline = System.nanoTime() + BOUND.toNanos();
        String body = "";
        while (System.nanoTime() < deadline) {
            if (PROJECTOR_FAILED.get() != null) {
                throw new AssertionError("the projector stopped", PROJECTOR_FAILED.get());
            }
            body = http.send(request, HttpResponse.BodyHandlers.ofString()).body();
            if (JSON.readTree(body).path("timeline").size() == entries) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("GET /api/jobs/" + jobId + " did not show " + entries + " timeline entries; it had " + body);
    }

    /** The topics job in compose.yaml, word for word, so the programs meet the topics production gives them. */
    private static void createTopicsAsComposeDoes() throws Exception {
        Map<String, String> common = Map.of("max.message.bytes", "8388608", "compression.type", "zstd");
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                    topic("board.snapshots", 6, "7776000000", common),
                    topic("job.events", JOB_EVENTS_PARTITIONS, "-1", common),
                    new NewTopic("board.events", 3, (short) 1).configs(Map.of("retention.ms", "-1", "compression.type", "zstd")),
                    new NewTopic("board.status", 3, (short) 1).configs(Map.of("cleanup.policy", "compact", "compression.type", "zstd")),
                    topic("dlq.board.snapshots", 1, "2592000000", common))).all().get();
        }
    }

    private static NewTopic topic(String name, int partitions, String retentionMs, Map<String, String> common) {
        Map<String, String> configs = new HashMap<>(common);
        configs.put("retention.ms", retentionMs);
        return new NewTopic(name, partitions, (short) 1).configs(configs);
    }

    private static Map<String, Object> job(long id, String title) {
        return Map.of(
                "id", id,
                "title", title,
                "absolute_url", "https://example.com/jobs/" + id,
                "location", Map.of("name", "Lisbon, Portugal"),
                "first_published", "2026-12-30T09:00:00Z",
                "content", "&lt;p&gt;Filler text for tests.&lt;/p&gt;");
    }

    private static void awaitApi(Predicate<List<String>> condition, Duration timeout) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(URI.create(api + "/api/jobs")).build();
        long deadline = System.nanoTime() + timeout.toNanos();
        List<String> jobIds = List.of();
        while (System.nanoTime() < deadline) {
            if (PROJECTOR_FAILED.get() != null) {
                throw new AssertionError("the projector stopped", PROJECTOR_FAILED.get());
            }
            JsonNode body = JSON.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
            jobIds = body.valueStream().map(job -> job.get("jobId").asString()).toList();
            if (condition.test(jobIds)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("GET /api/jobs did not show the expected job within " + timeout + "; it had " + jobIds);
    }

    /** Replaces the poller's Greenhouse reader with one pointed at the fake board; production checks untouched. */
    @Configuration(proxyBeanMethods = false)
    static class FakeBoard {
        @Bean
        FeedReader greenhouse() {
            return FakeGreenhouse.reader(GREENHOUSE.url("/"));
        }
    }
}
