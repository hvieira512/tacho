package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Objects;

/**
 * A job is gone from its board. Mirrors {@code schemas/job.closed.v1.json}. Carries no facts.
 *
 * @param snapshotId the snapshot that confirmed the close; null when no fetch closed it, as when its board was retired
 * @param lastSeenAt the fetch time of the last snapshot that had the job
 * @param firstMissingAt the first moment the job was known gone; it closed sometime between {@code lastSeenAt} and this
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JobClosed(
        String eventId,
        String jobId,
        String boardId,
        String companyId,
        String snapshotId,
        int version,
        Instant detectedAt,
        CloseReason reason,
        Instant lastSeenAt,
        Instant firstMissingAt) implements JobEvent {

    // Fail at the boundary, not three programs later: the schema's required fields may not be missing.
    public JobClosed {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(companyId, "companyId");
        Objects.requireNonNull(detectedAt, "detectedAt");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(lastSeenAt, "lastSeenAt");
        Objects.requireNonNull(firstMissingAt, "firstMissingAt");
        if (version < 2) throw new IllegalArgumentException("version must be at least 2, was " + version);
    }

    // Fixed for this record, so they are written out but never stored or read back.
    @JsonProperty
    public String type() {
        return "job.closed";
    }

    @JsonProperty
    public int schema() {
        return 1;
    }
}
