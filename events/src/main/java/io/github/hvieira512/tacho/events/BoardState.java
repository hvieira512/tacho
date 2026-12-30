package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * What the detector remembers about one board. Mirrors {@code schemas/board.state.v1.json}.
 *
 * @param baselined a complete snapshot has been seen, so a job id not in {@code jobIds} is really new; false when
 *     missing on the wire
 * @param jobIds every job id ever seen on the board, sorted
 * @param jobs job id to what the detector last said about it, sorted; empty when missing on the wire, since states
 *     written before facts were kept have none. Every key is in {@code jobIds}; a job id without an entry has no
 *     known facts yet
 * @param companyId the board's company, from the last complete snapshot; null until one has been seen
 * @param lastCompleteSnapshotId the last complete full snapshot, the only one an unchanged marker may repeat; null
 *     until one has been seen
 * @param heldSince the 30% guard is holding closes back, with the same jobs missing since this time; null when not
 * @param lastGoodCheckAt the time of the newest check that got an answer from the board (full, incomplete or
 *     unchanged); null until one has, and in states written before it was kept
 * @param lastCompleteCheckAt the time of the newest complete check: a complete full snapshot, or an unchanged marker
 *     repeating one; null until one has been seen, and in states written before it was kept
 * @param failedChecks failed checks in a row since the last good one; 0 when missing on the wire
 * @param failingSince the time of the first of those failed checks; null when there are none
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BoardState(
        String boardId,
        boolean baselined,
        List<String> jobIds,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, KnownJob> jobs,
        String companyId,
        String lastCompleteSnapshotId,
        Instant heldSince,
        Instant lastGoodCheckAt,
        Instant lastCompleteCheckAt,
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) int failedChecks,
        Instant failingSince) {

    public BoardState {
        Objects.requireNonNull(boardId, "boardId");
        jobIds = List.copyOf(Objects.requireNonNull(jobIds, "jobIds"));
        jobs = Collections.unmodifiableSortedMap(new TreeMap<>(jobs == null ? Map.of() : jobs));
        if (!new HashSet<>(jobIds).containsAll(jobs.keySet())) {
            throw new IllegalArgumentException("jobs has ids that are not in jobIds");
        }
        if (lastCompleteSnapshotId != null && companyId == null) {
            throw new IllegalArgumentException("a complete snapshot was seen, so the company is known");
        }
        if (failedChecks < 0) throw new IllegalArgumentException("failedChecks can't be negative, was " + failedChecks);
        if ((failedChecks > 0) != (failingSince != null)) {
            throw new IllegalArgumentException("failingSince is set exactly when there are failed checks");
        }
    }

    /** A board's jobs as of a check, with no health kept yet: see {@link #withHealth}. */
    public BoardState(String boardId, boolean baselined, List<String> jobIds, Map<String, KnownJob> jobs,
            String companyId, String lastCompleteSnapshotId, Instant heldSince) {
        this(boardId, baselined, jobIds, jobs, companyId, lastCompleteSnapshotId, heldSince, null, null, 0, null);
    }

    /** A board seen before any of this was kept: facts, closes or the last complete snapshot. */
    public BoardState(String boardId, boolean baselined, List<String> jobIds, Map<String, KnownJob> jobs) {
        this(boardId, baselined, jobIds, jobs, null, null, null);
    }

    /** The same jobs, with the board's health after a check. */
    public BoardState withHealth(Instant lastGoodCheckAt, Instant lastCompleteCheckAt, int failedChecks, Instant failingSince) {
        return new BoardState(boardId, baselined, jobIds, jobs, companyId, lastCompleteSnapshotId, heldSince,
                lastGoodCheckAt, lastCompleteCheckAt, failedChecks, failingSince);
    }

    /**
     * One job as the detector last wrote it.
     *
     * @param version the version of the job's latest event
     * @param facts the facts as of that event
     * @param status open when missing on the wire, since states written before closes were kept had only open jobs
     * @param lastSeenAt the fetch time of the last snapshot that listed the job; null in states written before it
     *     was kept, until the job is seen again
     * @param firstMissingAt the fetch time of the first complete check without the job since it was last seen; null
     *     while it is listed
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record KnownJob(int version, JobFacts facts, Status status, Instant lastSeenAt, Instant firstMissingAt) {

        public KnownJob {
            if (version < 1) throw new IllegalArgumentException("version must be at least 1, was " + version);
            Objects.requireNonNull(facts, "facts");
            status = status == null ? Status.OPEN : status;
            if (firstMissingAt != null && lastSeenAt == null) {
                throw new IllegalArgumentException("a job can only go missing after it was seen");
            }
            if (status == Status.CLOSED && firstMissingAt == null) {
                throw new IllegalArgumentException("a closed job went missing first");
            }
        }

        /** An open job listed by the snapshot fetched at {@code seenAt}. */
        public static KnownJob seen(int version, JobFacts facts, Instant seenAt) {
            return new KnownJob(version, facts, Status.OPEN, Objects.requireNonNull(seenAt, "seenAt"), null);
        }

        public enum Status {
            @JsonProperty("open") OPEN,
            @JsonProperty("closed") CLOSED
        }
    }
}
