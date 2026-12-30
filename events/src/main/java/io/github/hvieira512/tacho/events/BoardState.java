package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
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
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BoardState(
        String boardId,
        boolean baselined,
        List<String> jobIds,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, KnownJob> jobs) {

    public BoardState {
        Objects.requireNonNull(boardId, "boardId");
        jobIds = List.copyOf(Objects.requireNonNull(jobIds, "jobIds"));
        jobs = Collections.unmodifiableSortedMap(new TreeMap<>(jobs == null ? Map.of() : jobs));
        if (!new HashSet<>(jobIds).containsAll(jobs.keySet())) {
            throw new IllegalArgumentException("jobs has ids that are not in jobIds");
        }
    }

    /**
     * One job as the detector last wrote it.
     *
     * @param version the version of the job's latest event
     * @param facts the facts as of that event
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KnownJob(int version, JobFacts facts) {

        public KnownJob {
            if (version < 1) throw new IllegalArgumentException("version must be at least 1, was " + version);
            Objects.requireNonNull(facts, "facts");
        }
    }
}
