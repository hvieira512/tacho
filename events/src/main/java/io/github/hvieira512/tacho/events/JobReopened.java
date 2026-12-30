package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Objects;

/**
 * A closed job appeared on its board again, with all its facts. Mirrors {@code schemas/job.reopened.v1.json}.
 *
 * @param sourceDate the site's own date, as sent: an ISO date-time or a plain date; null when the site gives none
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JobReopened(
        String eventId,
        String jobId,
        String boardId,
        String companyId,
        String snapshotId,
        int version,
        Instant detectedAt,
        String sourceDate,
        JobFacts facts) implements JobEvent {

    // Fail at the boundary, not three programs later: the schema's required fields may not be missing.
    public JobReopened {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(companyId, "companyId");
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(detectedAt, "detectedAt");
        Objects.requireNonNull(facts, "facts");
        if (version < 3) throw new IllegalArgumentException("version must be at least 3, was " + version);
    }

    // Fixed for this record, so they are written out but never stored or read back.
    @JsonProperty
    public String type() {
        return "job.reopened";
    }

    @JsonProperty
    public int schema() {
        return 1;
    }
}
