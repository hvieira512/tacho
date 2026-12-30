package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * A job appeared on a board. Mirrors {@code schemas/job.posted.v1.json}.
 *
 * @param sourceDate the site's own date, as sent: an ISO date-time or a plain date; null when the site gives none
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JobPosted(
        String eventId,
        String jobId,
        String boardId,
        String companyId,
        String snapshotId,
        int version,
        Instant detectedAt,
        String sourceDate,
        JobFacts facts) {

    // Fixed for this record, so they are written out but never stored or read back.
    @JsonProperty
    public String type() {
        return "job.posted";
    }

    @JsonProperty
    public int schema() {
        return 1;
    }
}
