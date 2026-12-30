package io.github.hvieira512.tacho.poller;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.readers.FeedReader.Outcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Turns what a reader saw into the snapshot to send: a full one when the list changed, an unchanged marker when it
 * didn't, and a full one at least daily and first after every restart. A failed read is reported as failed, so the
 * detector can count it.
 *
 * <p>It remembers, in memory, the last complete snapshot actually sent per board. Memory is enough: after a restart
 * it is empty, so the first snapshot is full, which is what the design asks for anyway.
 */
// Used by the one scheduler thread only, so a plain map is enough.
class SnapshotDecider {

    static final Duration FULL_AT_LEAST_EVERY = Duration.ofHours(24);

    private record LastFull(String snapshotId, Instant takenAt, List<BoardSnapshot.Job> jobs) {}

    private final Clock clock;
    private final Map<String, LastFull> lastFullByBoard = new HashMap<>();

    SnapshotDecider(Clock clock) {
        this.clock = clock;
    }

    /**
     * @return the snapshot to send, or empty when a full snapshot is due but the board answered 304 (the caller then
     *     makes the reader forget its ETag and reads again)
     */
    Optional<BoardSnapshot> decide(Poller.Board board, Outcome outcome) {
        Instant now = clock.instant();
        LastFull last = lastFullByBoard.get(board.id());
        boolean lastIsFresh = last != null && now.isBefore(last.takenAt().plus(FULL_AT_LEAST_EVERY));
        return switch (outcome) {
            // Records compare by content, so comparing the lists is the content hash, without the hash.
            case Outcome.Complete complete when lastIsFresh && complete.jobs().equals(last.jobs()) ->
                    Optional.of(unchanged(board.id(), now, last));
            case Outcome.Complete complete -> Optional.of(full(board, now, true, complete.jobs()));
            case Outcome.Unchanged ignored when lastIsFresh -> Optional.of(unchanged(board.id(), now, last));
            // A full one is due (first since restart, or a day old) but the board only said "same": read again.
            case Outcome.Unchanged ignored -> Optional.empty();
            case Outcome.Incomplete incomplete -> Optional.of(full(board, now, false, incomplete.jobs()));
            // An exception without a message gives a null reason; the failure must still be counted.
            case Outcome.Failed failed -> Optional.of(new BoardSnapshot.Failed(UUID.randomUUID().toString(), board.id(), now,
                    Objects.requireNonNullElse(failed.reason(), "no reason given")));
        };
    }

    /**
     * Records a snapshot as delivered. Only a complete full one becomes what later markers point to: a partial list
     * must never stand in for the whole board.
     */
    void sent(BoardSnapshot snapshot) {
        if (snapshot instanceof BoardSnapshot.Full full && full.complete()) {
            lastFullByBoard.put(full.boardId(), new LastFull(full.snapshotId(), full.takenAt(), full.jobs()));
        }
    }

    private static BoardSnapshot.Full full(
            Poller.Board board, Instant now, boolean complete, List<BoardSnapshot.Job> jobs) {
        return new BoardSnapshot.Full(
                UUID.randomUUID().toString(), board.id(), board.companyId(), now, complete, jobs);
    }

    private static BoardSnapshot.Unchanged unchanged(String boardId, Instant now, LastFull last) {
        return new BoardSnapshot.Unchanged(UUID.randomUUID().toString(), boardId, now, last.snapshotId());
    }
}
