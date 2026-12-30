package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Some of an open job's facts changed. Mirrors {@code schemas/job.changed.v1.json}.
 *
 * @param changes fact name, as in {@link JobFacts}, to how it changed; only the facts that changed, at least one
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JobChanged(
        String eventId,
        String jobId,
        String boardId,
        String companyId,
        String snapshotId,
        int version,
        Instant detectedAt,
        Map<String, Change> changes) implements JobEvent {

    // Fail at the boundary, not three programs later: the schema's required fields may not be missing.
    public JobChanged {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(companyId, "companyId");
        Objects.requireNonNull(snapshotId, "snapshotId");
        Objects.requireNonNull(detectedAt, "detectedAt");
        if (version < 2) throw new IllegalArgumentException("version must be at least 2, was " + version);
        if (Objects.requireNonNull(changes, "changes").isEmpty()) throw new IllegalArgumentException("changes is empty");
        if (changes.containsKey("")) throw new IllegalArgumentException("changes has an empty fact name");
        // Sorted, so the facts of the same event are always written in the same order.
        changes = Collections.unmodifiableSortedMap(new TreeMap<>(changes));
    }

    /**
     * One fact, before and after.
     *
     * @param before the old value, as plain Java (String, List, Map, Number, Boolean); null when the job didn't
     *     have the fact
     * @param after the new value, likewise; null when the job no longer has the fact
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Change(Object before, Object after, FactSource source) {

        public Change {
            Objects.requireNonNull(source, "source");
        }
    }

    // Fixed for this record, so they are written out but never stored or read back.
    @JsonProperty
    public String type() {
        return "job.changed";
    }

    @JsonProperty
    public int schema() {
        return 1;
    }
}
