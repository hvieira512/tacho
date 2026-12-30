package io.github.hvieira512.tacho.poller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.readers.FeedReader.Outcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class SnapshotDeciderTest {

    private static final Poller.Board BOARD = new Poller.Board("greenhouse:acme", "acme", "greenhouse", "acme");
    private static final Instant START = Instant.parse("2026-12-30T10:00:00Z");
    private static final List<BoardSnapshot.Job> JOBS = List.of(job("1"), job("2"));

    private Instant now = START;
    private final SnapshotDecider decider =
            new SnapshotDecider(new Clock() {
                @Override
                public Instant instant() {
                    return now;
                }

                @Override
                public ZoneOffset getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(java.time.ZoneId zone) {
                    throw new UnsupportedOperationException();
                }
            });

    @Test
    void theFirstCompleteReadIsFull() {
        BoardSnapshot.Full full = assertInstanceOf(BoardSnapshot.Full.class, sendAndGet(new Outcome.Complete(JOBS)));

        assertTrue(full.complete());
        assertEquals(JOBS, full.jobs());
        assertEquals(BOARD.id(), full.boardId());
        assertEquals("acme", full.companyId());
        assertEquals(START, full.takenAt());
    }

    @Test
    void theSameListAgainIsAnUnchangedMarkerPointingAtTheFullOne() {
        BoardSnapshot first = sendAndGet(new Outcome.Complete(JOBS));
        now = now.plus(Duration.ofMinutes(10));

        BoardSnapshot.Unchanged unchanged =
                assertInstanceOf(BoardSnapshot.Unchanged.class, sendAndGet(new Outcome.Complete(List.copyOf(JOBS))));

        assertEquals(first.snapshotId(), unchanged.sameAs());
        assertEquals(now, unchanged.takenAt());
    }

    @Test
    void aChangedListIsFull() {
        sendAndGet(new Outcome.Complete(JOBS));

        assertInstanceOf(BoardSnapshot.Full.class, sendAndGet(new Outcome.Complete(List.of(job("1")))));
    }

    @Test
    void theSameListIsSentFullAgainOnceADayHasPassed() {
        sendAndGet(new Outcome.Complete(JOBS));
        now = now.plus(Duration.ofHours(24));

        assertInstanceOf(BoardSnapshot.Full.class, sendAndGet(new Outcome.Complete(JOBS)));
    }

    @Test
    void aSnapshotNotYetSentIsNotPointedAt() {
        decider.decide(BOARD, new Outcome.Complete(JOBS)); // decided, but the send failed

        assertInstanceOf(BoardSnapshot.Full.class, sendAndGet(new Outcome.Complete(JOBS)));
    }

    @Test
    void a304IsAnUnchangedMarkerWhileTheLastFullOneIsFresh() {
        BoardSnapshot first = sendAndGet(new Outcome.Complete(JOBS));

        BoardSnapshot.Unchanged unchanged =
                assertInstanceOf(BoardSnapshot.Unchanged.class, sendAndGet(new Outcome.Unchanged()));

        assertEquals(first.snapshotId(), unchanged.sameAs());
    }

    @Test
    void a304AfterADaySendsNothingSoTheBoardIsReadAgain() {
        sendAndGet(new Outcome.Complete(JOBS));
        now = now.plus(Duration.ofHours(24));

        assertTrue(decider.decide(BOARD, new Outcome.Unchanged()).isEmpty());
    }

    @Test
    void a304WithNothingSentYetSendsNothing() {
        assertTrue(decider.decide(BOARD, new Outcome.Unchanged()).isEmpty());
    }

    @Test
    void anIncompleteReadIsAPartialFullSnapshotThatMarkersNeverPointAt() {
        BoardSnapshot first = sendAndGet(new Outcome.Complete(JOBS));

        BoardSnapshot.Full partial =
                assertInstanceOf(BoardSnapshot.Full.class, sendAndGet(new Outcome.Incomplete(JOBS, "short")));
        BoardSnapshot.Unchanged unchanged =
                assertInstanceOf(BoardSnapshot.Unchanged.class, sendAndGet(new Outcome.Complete(JOBS)));

        assertFalse(partial.complete());
        assertEquals(first.snapshotId(), unchanged.sameAs());
    }

    @Test
    void aFailedReadIsReportedAndLeavesTheLastFullOneToPointAt() {
        BoardSnapshot first = sendAndGet(new Outcome.Complete(JOBS));

        BoardSnapshot.Failed failed = assertInstanceOf(BoardSnapshot.Failed.class, sendAndGet(new Outcome.Failed("HTTP 500")));
        BoardSnapshot.Failed noReason = assertInstanceOf(BoardSnapshot.Failed.class, sendAndGet(new Outcome.Failed(null)));

        assertEquals(BOARD.id(), failed.boardId());
        assertEquals(START, failed.takenAt());
        assertEquals("HTTP 500", failed.reason());
        assertEquals("no reason given", noReason.reason());
        BoardSnapshot.Unchanged next = assertInstanceOf(BoardSnapshot.Unchanged.class, sendAndGet(new Outcome.Complete(JOBS)));
        assertEquals(first.snapshotId(), next.sameAs());
    }

    @Test
    void boardsAreKeptApart() {
        sendAndGet(new Outcome.Complete(JOBS));

        BoardSnapshot other = decider.decide(new Poller.Board("greenhouse:other", "other", "greenhouse", "other"), new Outcome.Complete(JOBS)).orElseThrow();

        assertInstanceOf(BoardSnapshot.Full.class, other);
    }

    private BoardSnapshot sendAndGet(Outcome outcome) {
        BoardSnapshot snapshot = decider.decide(BOARD, outcome).orElseThrow();
        decider.sent(snapshot);
        return snapshot;
    }

    private static BoardSnapshot.Job job(String id) {
        return new BoardSnapshot.Job(
                null,
                new JobFacts(id, "Engineer " + id, "https://example.com/" + id, List.of("Porto"), WorkMode.UNKNOWN,
                        "sha256:" + id));
    }
}
