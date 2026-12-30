package io.github.hvieira512.tacho.poller;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.readers.FeedReader.Outcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns what a reader saw into the snapshot to send: a full one when the list changed, an unchanged marker when it
 * didn't, and a full one at least daily and first after every restart. A failed read sends nothing.
 *
 * <p>It remembers, in memory, the last complete snapshot actually sent per board. Memory is enough: after a restart
 * it is empty, so the first snapshot is full, which is what the design asks for anyway.
 */
class SnapshotDecider {

    static final Duration FULL_AT_LEAST_EVERY = Duration.ofHours(24);

    private record LastFull(String snapshotId, Instant takenAt, List<BoardSnapshot.Job> jobs) {}

    private final Clock clock;
    private final Map<String, LastFull> lastFullByBoard = new ConcurrentHashMap<>();

    SnapshotDecider(Clock clock) {
        this.clock = clock;
    }

    /** @return the snapshot to send, or empty when there is nothing trustworthy to report */
    Optional<BoardSnapshot> decide(String boardId, Outcome outcome) {
        Instant now = clock.instant();
        LastFull last = lastFullByBoard.get(boardId);
        boolean lastIsFresh = last != null && now.isBefore(last.takenAt().plus(FULL_AT_LEAST_EVERY));
        return switch (outcome) {
            // Records compare by content, so comparing the lists is the content hash, without the hash.
            case Outcome.Complete complete when lastIsFresh && complete.jobs().equals(last.jobs()) ->
                    Optional.of(unchanged(boardId, now, last));
            case Outcome.Complete complete -> Optional.of(full(boardId, now, true, complete.jobs()));
            case Outcome.Unchanged ignored when lastIsFresh -> Optional.of(unchanged(boardId, now, last));
            // The board said "same as your last complete read", which we still hold: send it again as a full one.
            case Outcome.Unchanged ignored when last != null -> Optional.of(full(boardId, now, true, last.jobs()));
            // ponytail: the reader keeps its ETag even when our send failed, so a board can answer 304 before we
            // have sent anything; we then wait for it to change. A way to make the reader forget its ETag closes this.
            case Outcome.Unchanged ignored -> Optional.empty();
            case Outcome.Incomplete incomplete -> Optional.of(full(boardId, now, false, incomplete.jobs()));
            case Outcome.Failed ignored -> Optional.empty();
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

    private static BoardSnapshot.Full full(String boardId, Instant now, boolean complete, List<BoardSnapshot.Job> jobs) {
        return new BoardSnapshot.Full(UUID.randomUUID().toString(), boardId, now, complete, jobs);
    }

    private static BoardSnapshot.Unchanged unchanged(String boardId, Instant now, LastFull last) {
        return new BoardSnapshot.Unchanged(UUID.randomUUID().toString(), boardId, now, last.snapshotId());
    }
}
