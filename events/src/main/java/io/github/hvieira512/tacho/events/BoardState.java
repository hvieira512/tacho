package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Objects;

/**
 * What the detector remembers about one board. Mirrors {@code schemas/board.state.v1.json}.
 *
 * @param baselined a complete snapshot has been seen, so a job id not in {@code jobIds} is really new; false when
 *     missing on the wire
 * @param jobIds every job id ever seen on the board, sorted
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BoardState(String boardId, boolean baselined, List<String> jobIds) {

    public BoardState {
        Objects.requireNonNull(boardId, "boardId");
        jobIds = List.copyOf(Objects.requireNonNull(jobIds, "jobIds"));
    }
}
