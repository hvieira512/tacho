package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.time.Instant;
import java.util.List;

/**
 * What one fetch of one board returned. Mirrors {@code schemas/board.snapshot.v1.json}.
 *
 * <p>There is no type field on the wire: Jackson tells the two kinds apart by which fields are present
 * ({@code jobs} or {@code sameAs}), exactly as the schema's {@code oneOf} does.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION)
@JsonSubTypes({@JsonSubTypes.Type(BoardSnapshot.Full.class), @JsonSubTypes.Type(BoardSnapshot.Unchanged.class)})
public sealed interface BoardSnapshot {

    String snapshotId();

    String boardId();

    Instant takenAt();

    /** The whole job list. Only a complete one may close jobs. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Full(String snapshotId, String boardId, Instant takenAt, boolean complete, List<Job> jobs)
            implements BoardSnapshot {

        public Full {
            jobs = List.copyOf(jobs);
        }
    }

    /** The board returned the same as an earlier snapshot, so its jobs aren't sent again. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Unchanged(String snapshotId, String boardId, Instant takenAt, String sameAs) implements BoardSnapshot {}

    /** @param sourceDate the site's own date, as sent; null when the site gives none */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Job(String sourceDate, JobFacts facts) {}
}
