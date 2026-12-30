package io.github.hvieira512.tacho.alerts;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The alerts program as it runs, against a real Kafka and PostgreSQL, pushing to a fake push service. The test plays
 * the projector: it writes {@code read} and moves {@code read.consumer_offset} itself.
 */
class AlertsTest {

    private static final String TOPIC = "job.events";
    private static final String BOARD = "greenhouse:soficonv";
    private static final Duration BOUND = Duration.ofSeconds(30);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7");
    private static final MockWebServer PUSH_SERVICE = new MockWebServer();
    private static final List<RecordedRequest> PUSHES = new CopyOnWriteArrayList<>();
    private static final AtomicInteger BUSY_ANSWERS = new AtomicInteger();

    private static KeyPair vapid;
    /** The phone's side: its key pair and auth secret, so the test can decrypt what the phone would get. */
    private static KeyPair phone;
    private static final byte[] AUTH = new byte[16];
    private static JdbcTemplate owner;
    private static Thread alerts;
    private static long oldEventOffset;
    private static int oldEventPartition;

    @BeforeAll
    static void start() throws Exception {
        Startables.deepStart(KAFKA, POSTGRES).join();
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration")
                .placeholders(Map.of("projector_password", "projector-test", "poller_password", "poller-test",
                        "api_password", "api-test", "alerts_password", "alerts-test"))
                .load()
                .migrate();
        owner = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 6, (short) 1))).all().get();
        }
        // No quiet hours and no merge window, so a push goes out on the next round whatever the time of the run.
        owner.update("update me.profile set quiet_hours_start = '00:00', quiet_hours_end = '00:00', merge_window_minutes = 0");

        PUSH_SERVICE.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                PUSHES.add(request);
                int code = switch (request.getUrl().encodedPath()) {
                    case "/gone" -> 410;
                    // Busy on the first try only.
                    case "/busy" -> BUSY_ANSWERS.getAndIncrement() == 0 ? 503 : 201;
                    default -> 201;
                };
                return new MockResponse.Builder().code(code).build();
            }
        });
        PUSH_SERVICE.start();
        vapid = p256();
        phone = p256();
        new SecureRandom().nextBytes(AUTH);
        subscribe("/push");

        // Already in the log before the alerts program ever ran: a first start begins after it, so it never alerts.
        insertJob(BOARD + ":old", "Backend Engineer");
        RecordMetadata old = publish(posted("old-event", BOARD + ":old", "Backend Engineer"));
        oldEventPartition = old.partition();
        oldEventOffset = old.offset();
        projectorPassed(old);

        startAlerts();
        // The first start saves the end of every partition at once.
        await(() -> count("select count(*) from me.alert_offset") == 6);
    }

    private static void startAlerts() {
        alerts = new Thread(() -> AlertsApplication.main(new String[] {
                "--spring.main.web-application-type=none",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=tacho_alerts",
                "--spring.datasource.password=alerts-test",
                "--kafka.bootstrap-servers=" + KAFKA.getBootstrapServers(),
                "--vapid.public-key=" + B64.encodeToString(uncompressed((ECPublicKey) vapid.getPublic())),
                "--vapid.private-key=" + B64.encodeToString(vapid.getPrivate().getEncoded()),
                "--tacho.alerts.send-every=PT0.2S"}), "alerts");
        alerts.setDaemon(true);
        alerts.start();
    }

    /** Interrupting its poll ends the loop, and main then closes its context, as a stopped container would. */
    private static void stopAlerts() throws InterruptedException {
        alerts.interrupt();
        alerts.join(Duration.ofSeconds(10));
    }

    @AfterAll
    static void stop() throws Exception {
        stopAlerts();
        PUSH_SERVICE.close();
    }

    @BeforeEach
    void forgetPushes() {
        PUSHES.clear();
    }

    @Test
    void a_first_start_begins_at_the_newest_event() {
        long next = owner.queryForObject("select next_offset from me.alert_offset where partition = ?", Long.class,
                oldEventPartition);

        assertEquals(oldEventOffset + 1, next);
        assertEquals(0, count("select count(*) from me.alert_pending where event_id = 'old-event'"));
        assertEquals(0, count("select count(*) from me.alert_sent where event_id = 'old-event'"));
    }

    @Test
    void a_matching_job_waits_for_the_projector_then_reaches_the_phone_encrypted() throws Exception {
        String jobId = BOARD + ":new";
        insertJob(jobId, "Backend Engineer");
        RecordMetadata event = publish(posted("new-event", jobId, "Backend Engineer"));

        // The projector hasn't passed it yet, so the alerts wait.
        Thread.sleep(1500);
        assertEquals(0, count("select count(*) from me.alert_pending where event_id = 'new-event'"));
        assertEquals(0, count("select count(*) from me.alert_sent where event_id = 'new-event'"));

        projectorPassed(event);
        await(() -> PUSHES.size() == 1);

        RecordedRequest push = PUSHES.getFirst();
        assertEquals("POST", push.getMethod());
        assertEquals("/push", push.getUrl().encodedPath());
        assertEquals("aes128gcm", push.getHeaders().get("Content-Encoding"));
        assertEquals("86400", push.getHeaders().get("TTL"));
        // VAPID: a JWT for this push service's origin, signed by Tacho's key, and that key's public half.
        String authorization = push.getHeaders().get("Authorization");
        assertTrue(authorization.startsWith("vapid t="), authorization);
        assertTrue(authorization.endsWith(", k=" + B64.encodeToString(uncompressed((ECPublicKey) vapid.getPublic()))),
                authorization);
        String jwt = authorization.substring("vapid t=".length(), authorization.indexOf(','));
        JsonNode claims = JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
        assertEquals(PUSH_SERVICE.url("/").toString().replaceAll("/$", ""), claims.get("aud").asString());
        assertEquals("https://github.com/hvieira512/tacho", claims.get("sub").asString());
        // Only the phone can read it: decrypted with the phone's key, it is the service worker's {title, body, url}.
        JsonNode payload = JSON.readTree(decrypt(push.getBody().toByteArray()));
        assertEquals("New matching job", payload.get("title").asString());
        assertEquals("Backend Engineer", payload.get("body").asString());
        assertEquals("/#/jobs/greenhouse%3Asoficonv%3Anew", payload.get("url").asString());

        await(() -> count("select count(*) from me.alert_sent where event_id = 'new-event'") == 1);
        String[] reasons = owner.queryForObject(
                "select reasons from me.alert_sent where event_id = 'new-event'", (rs, row) -> (String[]) rs.getArray(1).getArray());
        assertTrue(Arrays.asList(reasons).contains("title has \"engineer\""), Arrays.toString(reasons));
        assertEquals(1, owner.queryForObject("select profile_version from me.alert_sent where event_id = 'new-event'", Integer.class));
        assertEquals(0, count("select count(*) from me.alert_pending"));
    }

    @Test
    void a_reopen_alerts_only_a_day_after_its_close() throws Exception {
        Instant closed = Instant.parse("2026-12-30T12:00:00Z");
        RecordMetadata soon = reopen("soon", closed, closed.plus(Duration.ofHours(23)));
        reopen("late", closed, closed.plus(Duration.ofHours(25)));

        await(() -> count("select count(*) from me.alert_sent where event_id = 'reopen-late'") == 1);
        await(() -> PUSHES.size() == 1);
        await(() -> count("select next_offset from me.alert_offset where partition = " + soon.partition()) > soon.offset());
        assertEquals(0, count("select count(*) from me.alert_sent where event_id = 'reopen-soon'"));
        assertEquals(0, count("select count(*) from me.alert_pending where event_id = 'reopen-soon'"));
    }

    /** A job posted, closed at {@code closedAt} (as the projector's timeline has it), then reopened. */
    private static RecordMetadata reopen(String name, Instant closedAt, Instant reopenedAt) throws Exception {
        String jobId = BOARD + ":" + name;
        insertJob(jobId, "Backend Engineer");
        owner.update("insert into read.job_event values (?, 2, 'job.closed', ?::timestamptz, 'closed: vanished')",
                jobId, closedAt.toString());
        RecordMetadata event = publish(new JobReopened("reopen-" + name, jobId, BOARD, "sofico", "snapshot", 3, reopenedAt,
                null, new JobFacts(jobId, "Backend Engineer", "https://example.com/", List.of("Porto"), WorkMode.HYBRID,
                "sha256:00")));
        projectorPassed(event);
        return event;
    }

    @Test
    void an_event_that_arrives_while_the_program_is_down_is_pushed_once_after_a_restart() throws Exception {
        stopAlerts();
        String jobId = BOARD + ":restart";
        insertJob(jobId, "Backend Engineer");
        projectorPassed(publish(posted("restart-event", jobId, "Backend Engineer")));

        startAlerts();

        await(() -> PUSHES.size() == 1);
        Thread.sleep(1000);
        assertEquals(1, PUSHES.size());
        assertEquals(1, count("select count(*) from me.alert_sent where event_id = 'restart-event'"));
    }

    @Test
    void a_job_the_projector_has_already_closed_never_alerts() throws Exception {
        String jobId = BOARD + ":closed";
        insertJob(jobId, "Backend Engineer");
        owner.update("update read.job set status = 'closed', closed_at = now(), version = 2 where job_id = ?", jobId);
        RecordMetadata event = publish(posted("closed-event", jobId, "Backend Engineer"));
        projectorPassed(event);

        await(() -> count("select next_offset from me.alert_offset where partition = " + event.partition()) > event.offset());
        assertEquals(0, count("select count(*) from me.alert_pending where event_id = 'closed-event'"));
        assertEquals(0, count("select count(*) from me.alert_sent where event_id = 'closed-event'"));
    }

    @Test
    void a_busy_push_service_is_tried_once_more_and_a_broken_subscription_does_not_stop_the_others() throws Exception {
        subscribe("/busy");
        // Stored behind the API's back: not a point on the curve, so encrypting for it throws.
        owner.update("insert into me.push_subscription (endpoint, p256dh, auth) values (?, ?, ?)",
                PUSH_SERVICE.url("/broken").toString(), "B" + "A".repeat(86), B64.encodeToString(AUTH));
        holdAlert("busy-event", BOARD + ":busy");

        // /push once, /busy twice (503, then 201), /broken never reaches the service.
        await(() -> PUSHES.size() == 3);
        Thread.sleep(500);

        assertEquals(List.of("/busy", "/busy", "/push"),
                PUSHES.stream().map(r -> r.getUrl().encodedPath()).sorted().toList());
        owner.update("delete from me.push_subscription where endpoint not like '%/push'");
    }

    @Test
    void a_company_muted_while_its_alert_waits_never_alerts() throws Exception {
        owner.update("update me.profile set muted_company_ids = '{muted-co}'");
        owner.update("""
                insert into me.alert_pending (event_id, job_id, company_id, title, reasons, profile_version, created_at)
                values ('muted-event', 'j', 'muted-co', 'Backend Engineer', '{}', 1, now())""");

        await(() -> count("select count(*) from me.alert_pending") == 0);
        Thread.sleep(1000);

        assertEquals(List.of(), PUSHES);
        assertEquals(0, count("select count(*) from me.alert_sent where event_id = 'muted-event'"));
    }

    @Test
    void an_alert_already_recorded_as_sent_is_never_pushed_again() throws Exception {
        // As if the alert had been sent and then, somehow, held again: alert_sent is checked before every push.
        owner.update("insert into me.alert_sent values ('sent-event', 'j', now(), '{}', 1)");
        holdAlert("sent-event", BOARD + ":sent");

        await(() -> count("select count(*) from me.alert_pending") == 0);
        Thread.sleep(1000);

        assertEquals(List.of(), PUSHES);
    }

    @Test
    void a_subscription_the_push_service_says_is_gone_is_deleted() throws Exception {
        subscribe("/gone");
        holdAlert("gone-event", BOARD + ":gone");

        await(() -> count("select count(*) from me.push_subscription where endpoint like '%/gone'") == 0);

        // The other phone still got it, and is still subscribed.
        await(() -> PUSHES.size() == 2);
        assertEquals(1, count("select count(*) from me.push_subscription"));
    }

    private static void holdAlert(String eventId, String jobId) {
        owner.update("""
                insert into me.alert_pending (event_id, job_id, company_id, title, reasons, profile_version, created_at)
                values (?, ?, 'sofico', 'Backend Engineer', '{}', 1, now())""", eventId, jobId);
    }

    private static void subscribe(String path) {
        owner.update("insert into me.push_subscription (endpoint, p256dh, auth) values (?, ?, ?)",
                PUSH_SERVICE.url(path).toString(), B64.encodeToString(uncompressed((ECPublicKey) phone.getPublic())),
                B64.encodeToString(AUTH));
    }

    private static void insertJob(String jobId, String title) {
        owner.update("""
                insert into read.job (job_id, board_id, company_id, title, url, locations, work_mode, posted_at,
                                      first_seen_at, origin, version)
                values (?, ?, 'sofico', ?, 'https://example.com/', '{Porto}', 'hybrid', now(), now(), 'posted', 1)""",
                jobId, BOARD, title);
    }

    /** What the projector does after applying an event: its saved position moves past it. */
    private static void projectorPassed(RecordMetadata event) {
        owner.update("""
                insert into read.consumer_offset (topic, partition, next_offset) values (?, ?, ?)
                on conflict (topic, partition) do update set next_offset = greatest(read.consumer_offset.next_offset, excluded.next_offset)""",
                TOPIC, event.partition(), event.offset() + 1);
    }

    private static JobPosted posted(String eventId, String jobId, String title) {
        return new JobPosted(eventId, jobId, BOARD, "sofico", "snapshot", 1, Instant.parse("2026-12-30T12:00:00Z"), null,
                new JobFacts(jobId, title, "https://example.com/", List.of("Porto"), WorkMode.HYBRID, "sha256:00"));
    }

    private static RecordMetadata publish(JobEvent event) throws Exception {
        try (var producer = new KafkaProducer<String, String>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            return producer.send(new ProducerRecord<>(TOPIC, event.jobId(), JSON.writeValueAsString(event))).get();
        }
    }

    private static long count(String sql) {
        return owner.queryForObject(sql, Long.class);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + BOUND.toNanos();
        while (!condition.getAsBoolean()) {
            if (!alerts.isAlive()) throw new AssertionError("the alerts program stopped");
            if (System.nanoTime() > deadline) throw new AssertionError("not within " + BOUND);
            Thread.sleep(100);
        }
    }

    private static KeyPair p256() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static byte[] uncompressed(ECPublicKey key) {
        return ByteBuffer.allocate(65).put((byte) 4)
                .put(fixed32(key.getW().getAffineX())).put(fixed32(key.getW().getAffineY())).array();
    }

    private static byte[] fixed32(BigInteger n) {
        byte[] bytes = n.toByteArray();
        byte[] out = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, out, 32 - length, length);
        return out;
    }

    /** What the phone's browser does with an aes128gcm push (RFC 8291 and RFC 8188), one record. */
    private static String decrypt(byte[] body) throws Exception {
        ByteBuffer in = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        in.get(salt);
        in.getInt(); // record size
        byte[] senderKey = new byte[in.get()];
        in.get(senderKey);
        byte[] ciphertext = new byte[in.remaining()];
        in.get(ciphertext);

        var params = ((ECPublicKey) phone.getPublic()).getParams();
        var sender = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(
                new BigInteger(1, Arrays.copyOfRange(senderKey, 1, 33)),
                new BigInteger(1, Arrays.copyOfRange(senderKey, 33, 65))), params));
        var agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(phone.getPrivate());
        agreement.doPhase(sender, true);
        byte[] ecdhSecret = agreement.generateSecret();

        byte[] keyInfo = concat("WebPush: info\0".getBytes(UTF_8), uncompressed((ECPublicKey) phone.getPublic()), senderKey);
        byte[] ikm = hmac(hmac(AUTH, ecdhSecret), concat(keyInfo, new byte[] {1}));
        byte[] prk = hmac(salt, ikm);
        byte[] cek = Arrays.copyOf(hmac(prk, "Content-Encoding: aes128gcm\0\1".getBytes(UTF_8)), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, "Content-Encoding: nonce\0\1".getBytes(UTF_8)), 12);

        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);
        // The last record ends with the delimiter 2, then any padding zeros.
        int end = padded.length - 1;
        while (padded[end] == 0) end--;
        assertEquals(2, padded[end]);
        assertArrayEquals(new byte[] {4}, Arrays.copyOf(senderKey, 1));
        return new String(padded, 0, end, UTF_8);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        var out = ByteBuffer.allocate(Arrays.stream(parts).mapToInt(p -> p.length).sum());
        for (byte[] part : parts) out.put(part);
        return out.array();
    }
}
