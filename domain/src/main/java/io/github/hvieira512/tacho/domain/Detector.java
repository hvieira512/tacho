package io.github.hvieira512.tacho.domain;

import io.github.hvieira512.tacho.events.BoardEvent;
import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.BoardState;
import io.github.hvieira512.tacho.events.BoardStatus;
import io.github.hvieira512.tacho.events.BoardState.KnownJob;
import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Decides what happened on a board, given what it looked like before and a new snapshot. The only place in Tacho
 * that does. Pure: the same inputs always give the same events, with the same ids.
 */
public final class Detector {

    /** A job's first event, posted or discovered. Milestone 1 wrote only these, so a job it knew is at this version. */
    private static final int FIRST_VERSION = 1;

    // Can't be a real date, so a job without one never hashes like a job with one.
    private static final String NO_SOURCE_DATE = "\u0000null";

    /** How long a job must be missing from complete checks before it closes, and how long the 30% guard holds. */
    private static final Duration CLOSE_AFTER = Duration.ofHours(1);

    /** The 30% guard ignores boards losing fewer jobs than this, where one job is already a big share. */
    private static final int GUARD_MIN_JOBS = 5;

    /** Failed checks in a row, about half an hour at one every 10 minutes, before a board is unreachable. */
    private static final int UNREACHABLE_AFTER = 3;

    /** A longer time without a complete check is a gap: new jobs with no site date are discovered, not posted. */
    private static final Duration GAP = Duration.ofHours(24);

    private Detector() {}

    /**
     * The job events and board events a snapshot gives, and what to remember about the board afterwards.
     *
     * @param boardEvents for {@code board.events}: unreachable or recovered, at most one
     */
    public record Detection(List<JobEvent> events, List<BoardEvent> boardEvents, BoardState state) {

        public Detection {
            events = List.copyOf(events);
            boardEvents = List.copyOf(boardEvents);
        }

        /** The board's health after this check, for the compacted {@code board.status} topic. */
        public BoardStatus status() {
            return new BoardStatus(state.boardId(), state.lastGoodCheckAt(),
                    state.failedChecks() >= UNREACHABLE_AFTER ? state.failingSince() : null);
        }
    }

    /**
     * A board's very first check: every job on it is discovered, not posted, because nobody knows when it went up.
     * Until a complete snapshot has been seen, later checks keep discovering, since an incomplete list may have left
     * old jobs out. A first check that failed only starts counting failures.
     *
     * @throws IllegalArgumentException for an unchanged marker, which says nothing about a board never seen, or a
     *     full snapshot without its company
     */
    public static Detection firstCheck(BoardSnapshot snapshot) {
        if (snapshot instanceof BoardSnapshot.Unchanged) {
            throw new IllegalArgumentException("board " + snapshot.boardId() + " has never been checked, so an unchanged marker can't be read");
        }
        return check(new BoardState(snapshot.boardId(), false, List.of(), Map.of()), snapshot);
    }

    /**
     * Any later check: a job id never seen on the board before is posted, or discovered while the board has no
     * complete baseline yet. A known job whose facts differ from the last ones is changed, and a closed one that is
     * listed again is reopened, complete snapshot or not. Only complete checks close jobs: see {@link #closeMissing}.
     * An unchanged marker repeats the last complete snapshot at a later time; one that points anywhere else gives
     * no job events.
     *
     * <p>A failed check never touches jobs: it only counts. The {@value #UNREACHABLE_AFTER}rd in a row makes the board
     * unreachable, and the next check that gets any answer (full, incomplete or unchanged) recovers it. After more
     * than 24 hours without a complete check, whether the board was down or Tacho was off, a new job with no site date is
     * discovered rather than posted: nobody knows when it went up. Jobs missing after such a gap close by the usual
     * rules, between the last check that saw them and the first complete check without them.
     *
     * @throws IllegalArgumentException if the snapshot is for another board, or is full but has no company
     */
    public static Detection check(BoardState previous, BoardSnapshot snapshot) {
        if (!previous.boardId().equals(snapshot.boardId())) {
            throw new IllegalArgumentException("state is for board " + previous.boardId() + ", snapshot for " + snapshot.boardId());
        }
        return switch (snapshot) {
            case BoardSnapshot.Failed failed -> failed(previous, failed);
            case BoardSnapshot.Unchanged unchanged -> unchanged.sameAs().equals(previous.lastCompleteSnapshotId())
                    ? answered(previous, unchanged, true, repeatLastComplete(previous, unchanged))
                    : answered(previous, unchanged, false, new Detection(List.of(), List.of(), previous));
            case BoardSnapshot.Full full -> answered(previous, full, full.complete(), detect(previous, full));
        };
    }

    /** One more failed check in a row; the one that reaches {@value #UNREACHABLE_AFTER} makes the board unreachable. */
    private static Detection failed(BoardState previous, BoardSnapshot.Failed failed) {
        int failedChecks = previous.failedChecks() + 1;
        Instant since = failedChecks == 1 ? failed.takenAt() : previous.failingSince();
        List<BoardEvent> boardEvents = failedChecks == UNREACHABLE_AFTER
                ? List.of(new BoardEvent.Unreachable(hash(List.of(previous.boardId(), "board.unreachable",
                        failed.snapshotId(), since.toString())), previous.boardId(), failed.takenAt(), since))
                : List.of();
        return new Detection(List.of(), boardEvents, previous.withHealth(previous.lastGoodCheckAt(), previous.lastCompleteCheckAt(), failedChecks, since));
    }

    /** The board answered: a good check, which recovers the board if it was unreachable. */
    private static Detection answered(BoardState previous, BoardSnapshot snapshot, boolean complete, Detection jobs) {
        List<BoardEvent> boardEvents = previous.failedChecks() >= UNREACHABLE_AFTER
                ? List.of(new BoardEvent.Recovered(hash(List.of(previous.boardId(), "board.recovered", snapshot.snapshotId())),
                        previous.boardId(), snapshot.takenAt()))
                : List.of();
        return new Detection(jobs.events(), boardEvents, jobs.state().withHealth(snapshot.takenAt(),
                complete ? snapshot.takenAt() : previous.lastCompleteCheckAt(), 0, null));
    }

    private static Detection detect(BoardState previous, BoardSnapshot.Full snapshot) {
        if (snapshot.companyId() == null) {
            throw new IllegalArgumentException("full snapshot " + snapshot.snapshotId() + " has no companyId");
        }
        Set<String> seen = new TreeSet<>(previous.jobIds());
        Map<String, KnownJob> known = new TreeMap<>(previous.jobs());
        Set<String> inThisSnapshot = new HashSet<>();
        List<JobEvent> events = new ArrayList<>();
        Instant at = snapshot.takenAt();
        boolean afterGap = previous.lastCompleteCheckAt() != null && at.isAfter(previous.lastCompleteCheckAt().plus(GAP));
        for (BoardSnapshot.Job job : snapshot.jobs()) {
            String jobId = snapshot.boardId() + ":" + job.facts().siteJobId();
            if (!inThisSnapshot.add(jobId)) {
                continue; // listed twice: the first one counts
            }
            KnownJob last = known.get(jobId);
            if (seen.add(jobId)) {
                events.add(event(!previous.baselined() || (afterGap && job.sourceDate() == null), jobId, snapshot, job));
                known.put(jobId, KnownJob.seen(FIRST_VERSION, job.facts(), at));
            } else if (last == null) {
                // Known from a state written before facts were kept: nothing to compare with, so this is the baseline.
                known.put(jobId, KnownJob.seen(FIRST_VERSION, job.facts(), at));
            } else if (last.status() == KnownJob.Status.CLOSED) {
                int version = last.version() + 1;
                events.add(new JobReopened(firstEventId("job.reopened", jobId, snapshot.snapshotId(), job), jobId,
                        snapshot.boardId(), snapshot.companyId(), snapshot.snapshotId(), version, at, job.sourceDate(), job.facts()));
                known.put(jobId, KnownJob.seen(version, job.facts(), at));
            } else {
                Map<String, JobChanged.Change> changes = changes(last.facts(), job.facts());
                if (changes.isEmpty()) {
                    known.put(jobId, KnownJob.seen(last.version(), last.facts(), at));
                } else {
                    int version = last.version() + 1;
                    events.add(new JobChanged(changedEventId(jobId, snapshot.snapshotId(), changes), jobId, snapshot.boardId(),
                            snapshot.companyId(), snapshot.snapshotId(), version, at, changes));
                    known.put(jobId, KnownJob.seen(version, job.facts(), at));
                }
            }
        }
        if (!snapshot.complete()) {
            return new Detection(events, List.of(), new BoardState(snapshot.boardId(), previous.baselined(), List.copyOf(seen), known,
                    previous.companyId(), previous.lastCompleteSnapshotId(), previous.heldSince()));
        }
        Set<String> missing = new TreeSet<>();
        previous.jobs().forEach((jobId, job) -> {
            if (closable(job) && !inThisSnapshot.contains(jobId)) missing.add(jobId);
        });
        Instant heldSince = closeMissing(previous, snapshot.snapshotId(), snapshot.companyId(), at, missing, known, events);
        return new Detection(events, List.of(), new BoardState(snapshot.boardId(), true, List.copyOf(seen), known,
                snapshot.companyId(), snapshot.snapshotId(), heldSince));
    }

    /**
     * An unchanged marker: the board still lists exactly what the last complete snapshot did. So the jobs that were
     * missing from it are missing again, and every other open job is seen again.
     */
    private static Detection repeatLastComplete(BoardState previous, BoardSnapshot.Unchanged marker) {
        Map<String, KnownJob> known = new TreeMap<>(previous.jobs());
        Set<String> missing = new TreeSet<>();
        previous.jobs().forEach((jobId, job) -> {
            if (!closable(job)) return;
            if (job.firstMissingAt() != null) {
                missing.add(jobId);
            } else {
                known.put(jobId, KnownJob.seen(job.version(), job.facts(), marker.takenAt()));
            }
        });
        List<JobEvent> events = new ArrayList<>();
        Instant heldSince = closeMissing(previous, marker.snapshotId(), previous.companyId(), marker.takenAt(), missing, known, events);
        return new Detection(events, List.of(), new BoardState(previous.boardId(), previous.baselined(), previous.jobIds(), known,
                previous.companyId(), previous.lastCompleteSnapshotId(), heldSince));
    }

    /** Open, and seen since Tacho started keeping when, so a close can say when it was last there. */
    private static boolean closable(KnownJob job) {
        return job.status() == KnownJob.Status.OPEN && job.lastSeenAt() != null;
    }

    /**
     * A complete check without these open jobs. Each one closes once it has been missing for an hour, which takes at
     * least two complete checks; until then it only remembers when it first went missing. The 30% guard: when at
     * least {@value #GUARD_MIN_JOBS} jobs and more than 30% of the open ones are missing at once, it looks like a
     * broken feed, and nothing closes until the same jobs have stayed missing for an hour.
     *
     * @return when the guard started holding, or null when it isn't
     */
    private static Instant closeMissing(BoardState previous, String snapshotId, String companyId, Instant at,
            Set<String> missing, Map<String, KnownJob> known, List<JobEvent> events) {
        Set<String> missingBefore = new TreeSet<>();
        previous.jobs().forEach((jobId, job) -> {
            if (closable(job) && job.firstMissingAt() != null) missingBefore.add(jobId);
        });
        long open = previous.jobs().values().stream().filter(Detector::closable).count();
        boolean looksBroken = missing.size() >= GUARD_MIN_JOBS && missing.size() * 10L > open * 3;
        Instant heldSince = !looksBroken ? null
                : previous.heldSince() != null && missing.equals(missingBefore) ? previous.heldSince() : at;
        boolean holding = heldSince != null && at.isBefore(heldSince.plus(CLOSE_AFTER));
        for (String jobId : missing) {
            KnownJob job = known.get(jobId);
            Instant firstMissingAt = job.firstMissingAt() == null ? at : job.firstMissingAt();
            if (!holding && !at.isBefore(firstMissingAt.plus(CLOSE_AFTER))) {
                int version = job.version() + 1;
                events.add(new JobClosed(closedEventId(jobId, snapshotId, job.lastSeenAt(), firstMissingAt), jobId,
                        previous.boardId(), companyId, snapshotId, version, at, CloseReason.VANISHED, job.lastSeenAt(), firstMissingAt));
                known.put(jobId, new KnownJob(version, job.facts(), KnownJob.Status.CLOSED, job.lastSeenAt(), firstMissingAt));
            } else {
                known.put(jobId, new KnownJob(job.version(), job.facts(), KnownJob.Status.OPEN, job.lastSeenAt(), firstMissingAt));
            }
        }
        return holding ? heldSince : null;
    }

    /**
     * The facts that differ, named as in {@link JobFacts}. Locations are compared as a set, because feeds list them
     * in no fixed order. The site's job id is part of the job id, so it never differs.
     */
    private static Map<String, JobChanged.Change> changes(JobFacts before, JobFacts after) {
        Map<String, JobChanged.Change> changes = new TreeMap<>();
        addIfDifferent(changes, "title", before.title(), after.title());
        addIfDifferent(changes, "url", before.url(), after.url());
        if (!new HashSet<>(before.locations()).equals(new HashSet<>(after.locations()))) {
            changes.put("locations", new JobChanged.Change(before.locations(), after.locations(), FactSource.FEED));
        }
        addIfDifferent(changes, "workMode", before.workMode().wireName(), after.workMode().wireName());
        addIfDifferent(changes, "descriptionFingerprint", before.descriptionFingerprint(), after.descriptionFingerprint());
        return changes;
    }

    private static void addIfDifferent(Map<String, JobChanged.Change> changes, String fact, String before, String after) {
        if (!before.equals(after)) {
            changes.put(fact, new JobChanged.Change(before, after, FactSource.FEED));
        }
    }

    private static JobEvent event(boolean discovered, String jobId, BoardSnapshot.Full snapshot, BoardSnapshot.Job job) {
        String eventId = firstEventId(discovered ? "job.discovered" : "job.posted", jobId, snapshot.snapshotId(), job);
        return discovered
                ? new JobDiscovered(eventId, jobId, snapshot.boardId(), snapshot.companyId(), snapshot.snapshotId(),
                        FIRST_VERSION, snapshot.takenAt(), job.sourceDate(), job.facts())
                : new JobPosted(eventId, jobId, snapshot.boardId(), snapshot.companyId(), snapshot.snapshotId(),
                        FIRST_VERSION, snapshot.takenAt(), job.sourceDate(), job.facts());
    }

    /** A hash of what the event says, so the same event computed twice (a retry, a replay) has the same id. */
    private static String firstEventId(String type, String jobId, String snapshotId, BoardSnapshot.Job job) {
        var facts = job.facts();
        List<String> parts = new ArrayList<>(List.of(
                jobId, type, snapshotId,
                job.sourceDate() == null ? NO_SOURCE_DATE : job.sourceDate(),
                facts.siteJobId(), facts.title(), facts.url(), facts.workMode().wireName(),
                facts.descriptionFingerprint(),
                String.valueOf(facts.locations().size())));
        parts.addAll(facts.locations());
        return hash(parts);
    }

    /** Like {@link #firstEventId}: job, type, snapshot, reason and the two times. The version is left out. */
    private static String closedEventId(String jobId, String snapshotId, Instant lastSeenAt, Instant firstMissingAt) {
        return hash(List.of(jobId, "job.closed", snapshotId, CloseReason.VANISHED.wireName(),
                lastSeenAt.toString(), firstMissingAt.toString()));
    }

    /** Like {@link #firstEventId}: job, type, snapshot and each change, in fact-name order. The version is left out. */
    private static String changedEventId(String jobId, String snapshotId, Map<String, JobChanged.Change> changes) {
        List<String> parts = new ArrayList<>(List.of(jobId, "job.changed", snapshotId));
        changes.forEach((fact, change) -> {
            parts.add(fact);
            addValue(parts, change.before());
            addValue(parts, change.after());
        });
        return hash(parts);
    }

    // Every fact is a string or a list of strings; a list is written with its size first, so its end is never in doubt.
    private static void addValue(List<String> parts, Object value) {
        if (value instanceof List<?> list) {
            parts.add(String.valueOf(list.size()));
            list.forEach(item -> parts.add((String) item));
        } else {
            parts.add((String) value);
        }
    }

    /** Each part is written with its length first, so no title or link can make two different events read the same. */
    private static String hash(List<String> parts) {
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
