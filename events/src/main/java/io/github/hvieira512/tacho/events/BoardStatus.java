package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Objects;

/**
 * A board's latest health, on the compacted {@code board.status} topic. Mirrors {@code schemas/board.status.v1.json}.
 *
 * @param lastGoodCheckAt the time of the newest check that worked; null while the board has never answered
 * @param unreachableSince the time of the first failed check in the current run of failures; null while reachable
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BoardStatus(String boardId, Instant lastGoodCheckAt, Instant unreachableSince) {

    public BoardStatus {
        Objects.requireNonNull(boardId, "boardId");
    }
}
