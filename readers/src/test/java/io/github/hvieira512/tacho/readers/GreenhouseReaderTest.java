package io.github.hvieira512.tacho.readers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.readers.FeedReader.Outcome;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import okhttp3.Dns;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GreenhouseReaderTest {

    private final MockWebServer server = new MockWebServer();
    private final Deque<MockResponse> feedResponses = new ArrayDeque<>();
    private final List<RecordedRequest> feedRequests = new CopyOnWriteArrayList<>();
    private final TestClock clock = new TestClock(Instant.parse("2026-12-30T10:00:00Z"));
    private volatile String robotsTxt = "User-agent: *\nDisallow: /embed/\n";
    private volatile int robotsCode = 200;
    private GreenhouseReader reader;

    @BeforeEach
    void start() throws IOException {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getUrl().encodedPath().equals("/robots.txt")) {
                    return new MockResponse.Builder().code(robotsCode).body(robotsTxt).build();
                }
                feedRequests.add(request);
                return feedResponses.removeFirst();
            }
        });
        server.start();
        // The fake server is plain http on loopback; everything else stays as strict as production.
        Dns dns = host -> host.equals("internal.test")
                ? List.of(InetAddress.getByName("10.0.0.1"))
                : Dns.SYSTEM.lookup(host);
        PoliteHttpClient http = new PoliteHttpClient(
                clock, Duration.ZERO, false, a -> a.isLoopbackAddress() || PoliteHttpClient.isPublic(a), dns);
        reader = new GreenhouseReader(http, server.url("/"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void aWholeListIsCompleteAndMappedToFacts() {
        feedResponses.add(json(recording()));

        Outcome.Complete complete = assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));

        assertEquals(3, complete.jobs().size());
        BoardSnapshot.Job first = complete.jobs().getFirst();
        assertEquals("2026-11-12T08:45:51-05:00", first.sourceDate());
        JobFacts facts = first.facts();
        assertEquals("8938102002", facts.siteJobId());
        assertEquals("Account Manager", facts.title());
        assertEquals("https://complyadvantage.com/careers/jobs/8938102002?gh_jid=8938102002", facts.url());
        assertEquals(List.of("London, England, United Kingdom"), facts.locations());
        assertEquals(WorkMode.UNKNOWN, facts.workMode());
        assertEquals(DescriptionFingerprint.of("<p>Filler text for tests.</p>"), facts.descriptionFingerprint());
        assertEquals(3, complete.jobs().get(2).facts().locations().size(), "semicolon-joined places are split");

        RecordedRequest request = feedRequests.getFirst();
        assertEquals("/v1/boards/complyadvantage/jobs", request.getUrl().encodedPath());
        assertEquals("content=true", request.getUrl().encodedQuery());
        assertTrue(request.getHeaders().get("User-Agent")
                .matches("Tacho/\\S+ \\(\\+https://github\\.com/hvieira512/tacho\\)"));
    }

    @Test
    void aRemoteLocationGivesRemoteWorkMode() {
        feedResponses.add(json("""
                {"jobs": [{"id": 1, "title": "Engineer", "absolute_url": "https://example.com/1",
                           "location": {"name": "Remote - Portugal"}, "content": "x"}],
                 "meta": {"total": 1}}"""));

        Outcome.Complete complete = assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));

        assertEquals(WorkMode.REMOTE, complete.jobs().getFirst().facts().workMode());
        assertNull(complete.jobs().getFirst().sourceDate());
    }

    @Test
    void anUnchangedBoardAnswers304ToTheLastETag() {
        feedResponses.add(json(recording()).newBuilder().addHeader("ETag", "W/\"v1\"").build());
        feedResponses.add(new MockResponse.Builder().code(304).build());

        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));
        assertInstanceOf(Outcome.Unchanged.class, reader.read("complyadvantage"));

        assertNull(feedRequests.get(0).getHeaders().get("If-None-Match"));
        assertEquals("W/\"v1\"", feedRequests.get(1).getHeaders().get("If-None-Match"));
    }

    @Test
    void aForgottenBoardIsReadInFullAgain() {
        feedResponses.add(json(recording()).newBuilder().addHeader("ETag", "W/\"v1\"").build());
        feedResponses.add(json(recording()));

        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));
        reader.forget("complyadvantage");
        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));

        assertNull(feedRequests.get(1).getHeaders().get("If-None-Match"));
    }

    @Test
    void theETagOfAnIncompleteReadIsNotReused() {
        feedResponses.add(json("{\"jobs\": [], \"meta\": {\"total\": 2}}")
                .newBuilder()
                .addHeader("ETag", "\"partial\"")
                .build());
        feedResponses.add(json(recording()));

        assertInstanceOf(Outcome.Incomplete.class, reader.read("complyadvantage"));
        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));

        assertNull(feedRequests.get(1).getHeaders().get("If-None-Match"));
    }

    @Test
    void anHtmlPageFails() {
        feedResponses.add(new MockResponse.Builder()
                .addHeader("Content-Type", "text/html")
                .body("<html><body>We'll be right back</body></html>")
                .build());

        assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
    }

    @Test
    void aListShorterThanMetaTotalIsIncompleteAndKeepsTheJobsRead() {
        feedResponses.add(json(recording().replace("\"total\": 3", "\"total\": 5")));

        Outcome.Incomplete incomplete =
                assertInstanceOf(Outcome.Incomplete.class, reader.read("complyadvantage"));

        assertTrue(incomplete.reason().contains("meta.total"), incomplete.reason());
        assertEquals(3, incomplete.jobs().size());
    }

    @Test
    void aJobWithoutAWebLinkIsLeftOutAndTheReadIsIncomplete() {
        feedResponses.add(json("""
                {"jobs": [{"id": 1, "title": "Engineer", "absolute_url": "javascript:alert(1)"},
                          {"id": 2, "title": "Designer", "absolute_url": "https://example.com/2"}],
                 "meta": {"total": 2}}"""));

        Outcome.Incomplete incomplete =
                assertInstanceOf(Outcome.Incomplete.class, reader.read("complyadvantage"));

        assertEquals(List.of("2"), incomplete.jobs().stream().map(j -> j.facts().siteJobId()).toList());
    }

    @Test
    void jsonThatIsNotTheFeedFails() {
        feedResponses.add(json("{\"error\": \"board not found\"}"));

        assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
    }

    @Test
    void anErrorStatusFails() {
        feedResponses.add(new MockResponse.Builder().code(404).build());

        assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
    }

    @Test
    void retryAfterIsHonouredBeforeAskingAgain() {
        feedResponses.add(new MockResponse.Builder().code(429).addHeader("Retry-After", "120").build());
        feedResponses.add(json(recording()));

        assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
        clock.advance(Duration.ofSeconds(119));
        Outcome.Failed waiting = assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
        assertEquals(1, feedRequests.size(), "no request while the host asked us to wait");
        assertTrue(waiting.reason().contains("wait"), waiting.reason());

        clock.advance(Duration.ofSeconds(1));
        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));
    }

    @Test
    void aRedirectToAPrivateAddressIsRefused() {
        feedResponses.add(new MockResponse.Builder()
                .code(302)
                .addHeader("Location", "http://10.0.0.1/jobs")
                .build());

        Outcome.Failed failed = assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));

        assertTrue(failed.reason().contains("refused"), failed.reason());
    }

    @Test
    void aRedirectToANameThatResolvesPrivatelyIsRefused() {
        feedResponses.add(new MockResponse.Builder()
                .code(301)
                .addHeader("Location", "http://internal.test:" + server.getPort() + "/jobs")
                .build());

        Outcome.Failed failed = assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));

        assertTrue(failed.reason().contains("refused"), failed.reason());
    }

    @Test
    void robotsTxtDisallowingTheFeedIsRespected() {
        robotsTxt = "User-agent: *\nDisallow: /v1/\n";

        Outcome.Failed failed = assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));

        assertTrue(failed.reason().contains("robots.txt"), failed.reason());
        assertEquals(0, feedRequests.size());
    }

    @Test
    void aRobotsTxtAnswering429BlocksTheReadAndIsNotKept() {
        robotsCode = 429;

        assertInstanceOf(Outcome.Failed.class, reader.read("complyadvantage"));
        assertEquals(0, feedRequests.size());

        robotsCode = 200;
        feedResponses.add(json(recording()));
        assertInstanceOf(Outcome.Complete.class, reader.read("complyadvantage"));
    }

    private static MockResponse json(String body) {
        return new MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(body)
                .build();
    }

    private static String recording() {
        try (InputStream in =
                GreenhouseReaderTest.class.getResourceAsStream("/recordings/greenhouse-complyadvantage.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class TestClock extends Clock {
        private volatile Instant now;

        TestClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }
    }
}
