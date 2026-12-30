package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Objects;

/**
 * A job that was already on a board when Tacho first checked it. Mirrors {@code schemas/job.discovered.v1.json}.
 *
 * <p>Same fields as {@link JobPosted}; only the type differs, and readers never alert on it.
 *
 * @param sourceDate the site's own date, as sent: an ISO date-time or a plain date; null when the site gives none
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JobDiscovered(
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
    public JobDiscovered {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(companyId, "companyId");
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(detectedAt, "detectedAt");
        Objects.requireNonNull(facts, "facts");
        if (version < 1) throw new IllegalArgumentException("version must be at least 1, was " + version);
    }

    // Fixed for this record, so they are written out but never stored or read back.
    @JsonProperty
    public String type() {
        return "job.discovered";
    }

    @JsonProperty
    public int schema() {
        return 1;
    }
}
