package io.github.hvieira512.tacho.domain;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.BoardState;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobPosted;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Decides what happened on a board, given what it looked like before and a new snapshot. The only place in Tacho
 * that does. Pure: the same inputs always give the same events, with the same ids.
 */
public final class Detector {

    /** Every event milestone 1 writes is a job's first. */
    private static final int FIRST_VERSION = 1;

    // Can't be a real date, so a job without one never hashes like a job with one.
    private static final String NO_SOURCE_DATE = "\u0000null";

    private Detector() {}

    /** The events a snapshot gives, and what to remember about the board afterwards. */
    public record Detection(List<JobEvent> events, BoardState state) {

        public Detection {
            events = List.copyOf(events);
        }
    }

    /**
     * A board's very first check: every job on it is discovered, not posted, because nobody knows when it went up.
     * Until a complete snapshot has been seen, later checks keep discovering, since an incomplete list may have left
     * old jobs out.
     *
     * @throws IllegalArgumentException for an unchanged marker, which says nothing about a board never seen, or a
     *     full snapshot without its company
     */
    public static Detection firstCheck(BoardSnapshot snapshot) {
        if (!(snapshot instanceof BoardSnapshot.Full full)) {
            throw new IllegalArgumentException("board " + snapshot.boardId() + " has never been checked, so an unchanged marker can't be read");
        }
        return detect(new BoardState(full.boardId(), false, List.of()), full);
    }

    /**
     * Any later check: a job id never seen on the board before is posted, or discovered while the board has no
     * complete baseline yet. An unchanged marker gives nothing.
     *
     * @throws IllegalArgumentException if the snapshot is for another board, or is full but has no company
     */
    public static Detection check(BoardState previous, BoardSnapshot snapshot) {
        if (!previous.boardId().equals(snapshot.boardId())) {
            throw new IllegalArgumentException("state is for board " + previous.boardId() + ", snapshot for " + snapshot.boardId());
        }
        return switch (snapshot) {
            case BoardSnapshot.Unchanged unchanged -> new Detection(List.of(), previous);
            case BoardSnapshot.Full full -> detect(previous, full);
        };
    }

    private static Detection detect(BoardState previous, BoardSnapshot.Full snapshot) {
        if (snapshot.companyId() == null) {
            throw new IllegalArgumentException("full snapshot " + snapshot.snapshotId() + " has no companyId");
        }
        Set<String> seen = new TreeSet<>(previous.jobIds());
        List<JobEvent> events = new ArrayList<>();
        for (BoardSnapshot.Job job : snapshot.jobs()) {
            String jobId = snapshot.boardId() + ":" + job.facts().siteJobId();
            if (seen.add(jobId)) {
                events.add(event(!previous.baselined(), jobId, snapshot, job));
            }
        }
        return new Detection(events, new BoardState(snapshot.boardId(), previous.baselined() || snapshot.complete(), List.copyOf(seen)));
    }

    private static JobEvent event(boolean discovered, String jobId, BoardSnapshot.Full snapshot, BoardSnapshot.Job job) {
        String eventId = eventId(discovered ? "job.discovered" : "job.posted", jobId, snapshot.snapshotId(), job);
        return discovered
                ? new JobDiscovered(eventId, jobId, snapshot.boardId(), snapshot.companyId(), snapshot.snapshotId(),
                        FIRST_VERSION, snapshot.takenAt(), job.sourceDate(), job.facts())
                : new JobPosted(eventId, jobId, snapshot.boardId(), snapshot.companyId(), snapshot.snapshotId(),
                        FIRST_VERSION, snapshot.takenAt(), job.sourceDate(), job.facts());
    }

    /**
     * A hash of what the event says, so the same event computed twice (a retry, a replay) has the same id. Each part
     * is written with its length first, so no title or link can make two different events read the same.
     */
    private static String eventId(String type, String jobId, String snapshotId, BoardSnapshot.Job job) {
        var facts = job.facts();
        List<String> parts = new ArrayList<>(List.of(
                jobId, type, snapshotId,
                job.sourceDate() == null ? NO_SOURCE_DATE : job.sourceDate(),
                facts.siteJobId(), facts.title(), facts.url(), facts.workMode().wireName(),
                facts.descriptionFingerprint(),
                String.valueOf(facts.locations().size())));
        parts.addAll(facts.locations());

        StringBuilder canonical = new StringBuilder();
        for (String part : parts) {
            canonical.append(part.length()).append(':').append(part).append(';');
        }
        return "sha256:" + HexFormat.of().formatHex(sha256(canonical.toString()));
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime has SHA-256", e);
        }
    }
}
