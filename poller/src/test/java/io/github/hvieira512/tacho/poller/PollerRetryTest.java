package io.github.hvieira512.tacho.poller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.readers.FeedReader;
import io.github.hvieira512.tacho.readers.FeedReader.Outcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;

/** When the reader's ETag would hide the jobs a full snapshot needs, the poller makes it forget. */
class PollerRetryTest {

    private static final Poller.Board BOARD = new Poller.Board("greenhouse:acme", "acme", "greenhouse", "acme");
    private static final List<BoardSnapshot.Job> JOBS = List.of(new BoardSnapshot.Job(
            null, new JobFacts("1", "Engineer", "https://example.com/1", List.of(), WorkMode.UNKNOWN, "sha256:1")));

    private final FakeReader reader = new FakeReader();
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final Poller poller = new Poller(
            null,
            Map.of("greenhouse", reader),
            kafka,
            Clock.fixed(Instant.parse("2026-12-30T10:00:00Z"), ZoneOffset.UTC),
            Duration.ZERO);

    @Test
    void a304WhenAFullSnapshotIsDueForgetsTheETagAndReadsAgainAtOnce() throws Exception {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        reader.outcomes.add(new Outcome.Unchanged());
        reader.outcomes.add(new Outcome.Complete(JOBS));

        poller.poll(BOARD);

        assertEquals(List.of("read", "forget", "read"), reader.calls);
        verify(kafka).send(eq(Poller.TOPIC), eq(BOARD.id()), any(String.class));
    }

    @Test
    void aFailedSendForgetsTheETag() {
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        reader.outcomes.add(new Outcome.Complete(JOBS));

        assertThrows(Exception.class, () -> poller.poll(BOARD));

        assertEquals(List.of("read", "forget"), reader.calls);
    }

    @Test
    void a304AfterAFreshFullSnapshotIsJustAMarker() throws Exception {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        reader.outcomes.add(new Outcome.Complete(JOBS));
        reader.outcomes.add(new Outcome.Unchanged());

        poller.poll(BOARD);
        poller.poll(BOARD);

        assertEquals(List.of("read", "read"), reader.calls);
        verify(kafka, times(2)).send(eq(Poller.TOPIC), eq(BOARD.id()), any(String.class));
    }

    private static final class FakeReader implements FeedReader {
        final Deque<Outcome> outcomes = new ArrayDeque<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public Outcome read(String board) {
            calls.add("read");
            return outcomes.removeFirst();
        }

        @Override
        public void forget(String board) {
            calls.add("forget");
        }
    }
}
