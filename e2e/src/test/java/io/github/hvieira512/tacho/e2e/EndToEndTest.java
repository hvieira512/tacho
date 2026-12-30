package io.github.hvieira512.tacho.e2e;

import io.github.hvieira512.tacho.api.ApiApplication;
import io.github.hvieira512.tacho.detector.DetectorApplication;
import io.github.hvieira512.tacho.poller.PollerApplication;
import io.github.hvieira512.tacho.projector.ProjectorApplication;
import io.github.hvieira512.tacho.readers.FakeGreenhouse;
import io.github.hvieira512.tacho.readers.FeedReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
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

/**
 * The whole of milestone 1 at once: poller, detector, projector and API, each its own Spring application as in
 * production, against a real Kafka and PostgreSQL. Only Greenhouse is fake. A job added to the board must reach
 * {@code GET /api/jobs}, and the test measures the pipeline: from the board's answer with the new job to the API
 * listing it. The 15-minute gate is the poll interval plus its jitter plus this measured time.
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

    private static final List<ConfigurableApplicationContext> APPS = new ArrayList<>();
    private static String api;
    private static Thread projector;
    /** Why the projector's thread ended, if it did; checked while waiting, so a crash fails fast and says why. */
    private static final AtomicReference<Throwable> PROJECTOR_FAILED = new AtomicReference<>();

    @BeforeAll
    static void startEverything() throws Exception {
        Startables.deepStart(KAFKA, POSTGRES).join();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of(
                        "poller_password", "poller-e2e", "projector_password", "projector-e2e", "api_password", "api-e2e"))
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
        APPS.reversed().forEach(ConfigurableApplicationContext::close);
        // Interrupting its poll ends the loop, and main then closes the projector's context.
        projector.interrupt();
        projector.join(Duration.ofSeconds(10));
        GREENHOUSE.close();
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

    /** The topics job in compose.yaml, word for word, so the programs meet the topics production gives them. */
    private static void createTopicsAsComposeDoes() throws Exception {
        Map<String, String> common = Map.of("max.message.bytes", "8388608", "compression.type", "zstd");
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(
                    topic("board.snapshots", 6, "7776000000", common),
                    topic("job.events", 6, "-1", common),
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
