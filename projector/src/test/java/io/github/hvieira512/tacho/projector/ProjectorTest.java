package io.github.hvieira512.tacho.projector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.persistence.JobRow;
import io.github.hvieira512.tacho.persistence.JobRowRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** The projector against a real Kafka and a real PostgreSQL, migrated with the real migrations. */
@SpringBootTest(properties = ProjectorApplication.SCHEMA + "=read")
class ProjectorTest {

    private static final String PROJECTOR_PASSWORD = "projector-test";
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant DETECTED = Instant.parse("2026-12-30T09:40:00Z");
    private static final Instant LATER = Instant.parse("2026-12-30T11:40:00Z");

    // Started once for the whole class; Testcontainers removes them when the JVM ends.
    static {
        POSTGRES.start();
        KAFKA.start();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of("projector_password", PROJECTOR_PASSWORD, "poller_password", "poller-test", "api_password", "api-test", "alerts_password", "alerts-test"))
                .load()
                .migrate();
    }

    @DynamicPropertySource
    static void connectAsTheProjector(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "tacho_projector");
        registry.add("spring.datasource.password", () -> PROJECTOR_PASSWORD);
    }

    @Autowired
    Projection projection;

    @Autowired
    JobRowRepository jobs;

    @Autowired
    JdbcTemplate jdbc;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    // A fresh topic per test, so each test starts from an empty log and no saved position.
    private final String topic = "job.events." + UUID.randomUUID();
    private Projector projector;

    @BeforeEach
    void createTopic() throws Exception {
        try (var admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get();
        }
        projector = new Projector(KAFKA.getBootstrapServers(), topic, projection);
    }

    @AfterEach
    void stopExecutor() {
        projector.stop();
        executor.shutdownNow();
    }

    @Test
    void postedEventsLandInReadJob() throws Exception {
        send(posted("withDate", 1, "Backend Engineer", "2026-12-29"), posted("withoutDate", 1, "SRE", null));

        runUntilPast(2);

        JobRow withDate = jobs.findById(jobId("withDate")).orElseThrow();
        assertEquals("Backend Engineer", withDate.getTitle());
        assertEquals("greenhouse:riskified", withDate.getBoardId());
        assertEquals("riskified", withDate.getCompanyId());
        assertEquals("https://job-boards.greenhouse.io/riskified/jobs/1", withDate.getUrl());
        assertEquals(List.of("Lisbon, Portugal", "Porto, Portugal"), withDate.getLocations());
        assertEquals("hybrid", withDate.getWorkMode());
        assertEquals("2026-12-29", withDate.getSourceDate());
        assertEquals(Instant.parse("2026-12-29T00:00:00Z"), withDate.getPostedAt());
        assertEquals(DETECTED, withDate.getFirstSeenAt());
        assertEquals("posted", withDate.getOrigin());
        assertEquals("open", withDate.getStatus());
        assertEquals(1, withDate.getVersion());

        assertEquals(DETECTED, jobs.findById(jobId("withoutDate")).orElseThrow().getPostedAt());
    }

    @Test
    void discoveredEventsLandInReadJobMarkedAsDiscovered() throws Exception {
        JobPosted template = posted("found", 1, "Data Engineer", "2026-12-01");
        send(new JobDiscovered(template.eventId(), template.jobId(), template.boardId(), template.companyId(),
                template.snapshotId(), 1, DETECTED, template.sourceDate(), template.facts()));

        runUntilPast(1);

        JobRow row = jobs.findById(jobId("found")).orElseThrow();
        assertEquals("discovered", row.getOrigin());
        assertEquals("Data Engineer", row.getTitle());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), row.getPostedAt());
    }

    @Test
    void aRestartCarriesOnFromTheSavedPositionAndReadsNothingAgain() throws Exception {
        send(posted("first", 1, "Backend Engineer", null));
        runUntilPast(1);
        projector.stop();

        // Make the row look unapplied. If the restart read the first event again, the version guard would let it
        // through and put the title back; only seeking to the saved position keeps this edit.
        jdbc.update("update read.job set title = 'edited by the test', version = 0 where job_id = ?", jobId("first"));

        send(posted("second", 1, "SRE", null));
        projector = new Projector(KAFKA.getBootstrapServers(), topic, projection);
        runUntilPast(2);

        assertEquals("edited by the test", jobs.findById(jobId("first")).orElseThrow().getTitle());
        assertEquals("SRE", jobs.findById(jobId("second")).orElseThrow().getTitle());
    }

    @Test
    void aJobChangesClosesAndReopensAndItsTimelineRecordsEachStep() throws Exception {
        send(posted("job", 1, "Backend Engineer", null),
                changed("job", 2, Map.of(
                        "title", change("Backend Engineer", "Senior Backend Engineer"),
                        "locations", change(List.of("Lisbon, Portugal", "Porto, Portugal"), List.of("Remote")))),
                changed("job", 3, Map.of("descriptionFingerprint", change("sha256:9b2e7d41c0a3f685", "sha256:00"))),
                closed("job", 4));
        runUntilPast(4);

        JobRow changedThenClosed = jobs.findById(jobId("job")).orElseThrow();
        assertEquals("Senior Backend Engineer", changedThenClosed.getTitle());
        assertEquals(List.of("Remote"), changedThenClosed.getLocations());
        assertEquals("hybrid", changedThenClosed.getWorkMode(), "a fact that didn't change keeps its value");
        assertEquals("closed", changedThenClosed.getStatus());
        assertEquals(LATER, changedThenClosed.getClosedAt());
        assertEquals(4, changedThenClosed.getVersion());

        JobPosted again = posted("job", 5, "Staff Engineer", null);
        send(new JobReopened("sha256:reopened", again.jobId(), again.boardId(), again.companyId(), "snapshot-5", 5,
                LATER.plusSeconds(3600), null, again.facts()));
        projector = new Projector(KAFKA.getBootstrapServers(), topic, projection);
        runUntilPast(5);

        JobRow reopened = jobs.findById(jobId("job")).orElseThrow();
        assertEquals("open", reopened.getStatus());
        assertNull(reopened.getClosedAt());
        assertEquals("Staff Engineer", reopened.getTitle());
        assertEquals(DETECTED, reopened.getPostedAt(), "without a site date, the first sighting stays the posted date");
        assertEquals(DETECTED, reopened.getFirstSeenAt());
        assertEquals("posted", reopened.getOrigin());
        assertEquals(5, reopened.getVersion());

        assertEquals(List.of(
                        "1 job.posted posted",
                        "2 job.changed locations and title changed",
                        "3 job.changed description updated",
                        "4 job.closed closed: vanished",
                        "5 job.reopened reopened"),
                timeline("job"));
    }

    @Test
    void aWorkModeChangeUpdatesTheJobAndAFactReadJobDoesNotKeepOnlyReachesTheTimeline() throws Exception {
        send(posted("job", 1, "Backend Engineer", null),
                changed("job", 2, Map.of("workMode", change("hybrid", "remote"), "siteJobId", change("1", "2"))));

        runUntilPast(2);

        JobRow row = jobs.findById(jobId("job")).orElseThrow();
        assertEquals("remote", row.getWorkMode());
        assertEquals("Backend Engineer", row.getTitle());
        assertEquals(2, row.getVersion());
        assertEquals(List.of("1 job.posted posted", "2 job.changed site id and work mode changed"), timeline("job"));
    }

    @Test
    void aReopenWithoutASiteDateKeepsTheDatesTheJobHad() throws Exception {
        JobPosted post = posted("job", 1, "Backend Engineer", "2026-12-29");
        send(post, closed("job", 2),
                new JobReopened("sha256:reopened", post.jobId(), post.boardId(), post.companyId(), "snapshot-3", 3,
                        LATER.plusSeconds(3600), null, post.facts()));

        runUntilPast(3);

        JobRow row = jobs.findById(jobId("job")).orElseThrow();
        assertEquals("open", row.getStatus());
        assertEquals("2026-12-29", row.getSourceDate());
        assertEquals(Instant.parse("2026-12-29T00:00:00Z"), row.getPostedAt());
    }

    @Test
    void aChangeToAClosedJobStopsTheProjectorInsteadOfReopeningIt() throws Exception {
        send(posted("job", 1, "Backend Engineer", null), closed("job", 2),
                changed("job", 3, Map.of("title", change("Backend Engineer", "SRE"))));

        Future<?> run = executor.submit(projector::run);

        var failure = assertThrows(ExecutionException.class, () -> run.get(60, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals("closed", jobs.findById(jobId("job")).orElseThrow().getStatus());
    }

    @Test
    void anEventAlreadyAppliedChangesNothing() throws Exception {
        send(posted("job", 1, "Backend Engineer", null), posted("job", 1, "A different title", null));

        runUntilPast(2);

        JobRow row = jobs.findById(jobId("job")).orElseThrow();
        assertEquals("Backend Engineer", row.getTitle());
        assertEquals(1, row.getVersion());
        assertEquals(List.of("1 job.posted posted"), timeline("job"));
    }

    @Test
    void anUnknownEventTypeIsSkippedAndTheProjectorCarriesOn() throws Exception {
        try (var producer = producer()) {
            producer.send(new ProducerRecord<>(topic, jobId("job"), "{\"type\":\"job.renamed\",\"jobId\":\"x\"}")).get();
        }
        send(posted("job", 1, "Backend Engineer", null));

        runUntilPast(2);

        assertEquals("Backend Engineer", jobs.findById(jobId("job")).orElseThrow().getTitle());
    }

    @Test
    void anUnreadableSiteDateFallsBackToFirstSeen() throws Exception {
        send(posted("job", 1, "Backend Engineer", "last Tuesday"));

        runUntilPast(1);

        JobRow row = jobs.findById(jobId("job")).orElseThrow();
        assertEquals(DETECTED, row.getPostedAt());
        assertEquals("last Tuesday", row.getSourceDate());
    }

    @Test
    void aVersionGapStopsTheProjectorWithoutApplyingOrSkipping() throws Exception {
        send(posted("job", 2, "Backend Engineer", null));

        Future<?> run = executor.submit(projector::run);

        var failure = assertThrows(ExecutionException.class, () -> run.get(60, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("Version gap for job " + jobId("job")),
                failure.getCause().getMessage());
        assertFalse(jobs.existsById(jobId("job")));
        assertEquals(0, savedOffsets(), "the position must not move past the event it couldn't apply");
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{\"type\":\"job.posted\",\"jobId\":\"missing the rest\"}"})
    void anUnreadableMessageStopsTheProjector(String message) throws Exception {
        try (var producer = producer()) {
            producer.send(new ProducerRecord<>(topic, jobId("job"), message)).get();
        }

        Future<?> run = executor.submit(projector::run);

        assertThrows(ExecutionException.class, () -> run.get(60, TimeUnit.SECONDS));
        assertEquals(0, savedOffsets(), "the position must not move past a message it couldn't read");
    }

    private String jobId(String name) {
        return "greenhouse:riskified:" + topic + ":" + name;
    }

    private JobPosted posted(String name, int version, String title, String sourceDate) {
        var facts = new JobFacts("1", title, "https://job-boards.greenhouse.io/riskified/jobs/1",
                List.of("Lisbon, Portugal", "Porto, Portugal"), WorkMode.HYBRID, "sha256:9b2e7d41c0a3f685");
        return new JobPosted("sha256:" + name + version, jobId(name), "greenhouse:riskified", "riskified",
                "snapshot-1", version, DETECTED, sourceDate, facts);
    }

    private JobChanged changed(String name, int version, Map<String, JobChanged.Change> changes) {
        return new JobChanged("sha256:" + name + version, jobId(name), "greenhouse:riskified", "riskified",
                "snapshot-" + version, version, DETECTED, changes);
    }

    private JobClosed closed(String name, int version) {
        return new JobClosed("sha256:closed" + name + version, jobId(name), "greenhouse:riskified", "riskified",
                "snapshot-" + version, version, LATER, CloseReason.VANISHED, DETECTED, LATER);
    }

    private static JobChanged.Change change(Object before, Object after) {
        return new JobChanged.Change(before, after, FactSource.FEED);
    }

    /** The job's timeline rows, oldest first, as "version type summary". */
    private List<String> timeline(String name) {
        return jdbc.queryForList(
                "select version || ' ' || type || ' ' || summary from read.job_event where job_id = ? order by version",
                String.class, jobId(name));
    }

    private KafkaProducer<String, String> producer() {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class));
    }

    private void send(JobEvent... events) throws Exception {
        try (var producer = producer()) {
            for (JobEvent event : events) {
                producer.send(new ProducerRecord<>(topic, event.jobId(), JSON.writeValueAsString(event))).get();
            }
        }
    }

    /** Runs the projector until it has saved a position past this many records in total, then stops it. */
    private void runUntilPast(long records) throws Exception {
        Future<?> run = executor.submit(projector::run);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (savedOffsets() < records) {
            if (run.isDone()) run.get(); // surfaces the projector's error
            if (System.nanoTime() > deadline) throw new AssertionError("projector did not reach " + records);
            Thread.sleep(100);
        }
        projector.stop();
        run.get(10, TimeUnit.SECONDS);
    }

    private long savedOffsets() {
        return jdbc.queryForObject(
                "select coalesce(sum(next_offset), 0) from read.consumer_offset where topic = ?", Long.class, topic);
    }
}
