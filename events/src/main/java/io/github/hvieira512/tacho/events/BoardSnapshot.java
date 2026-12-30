package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * What one fetch of one board returned. Mirrors {@code schemas/board.snapshot.v1.json}.
 *
 * <p>There is no type field on the wire: Jackson tells the three kinds apart by which fields are present
 * ({@code jobs}, {@code sameAs} or {@code reason}), exactly as the schema's {@code oneOf} does.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION)
@JsonSubTypes({
    @JsonSubTypes.Type(BoardSnapshot.Full.class),
    @JsonSubTypes.Type(BoardSnapshot.Unchanged.class),
    @JsonSubTypes.Type(BoardSnapshot.Failed.class)
})
public sealed interface BoardSnapshot {

    String snapshotId();

    String boardId();

    Instant takenAt();

    /**
     * The whole job list. Only a complete one may close jobs.
     *
     * @param companyId the board's company; null only in snapshots written before the field existed
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Full(String snapshotId, String boardId, String companyId, Instant takenAt, boolean complete, List<Job> jobs)
            implements BoardSnapshot {

        public Full {
            Objects.requireNonNull(snapshotId, "snapshotId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(takenAt, "takenAt");
            jobs = List.copyOf(Objects.requireNonNull(jobs, "jobs"));
        }
    }

    /** The board returned the same as an earlier snapshot, so its jobs aren't sent again. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Unchanged(String snapshotId, String boardId, Instant takenAt, String sameAs) implements BoardSnapshot {

        public Unchanged {
            Objects.requireNonNull(snapshotId, "snapshotId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(takenAt, "takenAt");
            Objects.requireNonNull(sameAs, "sameAs");
        }
    }

    /**
     * The check got no usable answer: refused, unreachable, an error status, or a page that isn't the feed. It says
     * nothing about the jobs; it only counts towards the board being unreachable.
     *
     * @param reason what went wrong, for a person reading the topic
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Failed(String snapshotId, String boardId, Instant takenAt, String reason) implements BoardSnapshot {

        public Failed {
            Objects.requireNonNull(snapshotId, "snapshotId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(takenAt, "takenAt");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** @param sourceDate the site's own date, as sent; null when the site gives none */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Job(String sourceDate, JobFacts facts) {

        public Job {
            Objects.requireNonNull(facts, "facts");
        }
    }
}
