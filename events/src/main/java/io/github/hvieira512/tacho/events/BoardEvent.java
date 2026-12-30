package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Objects;

/**
 * Something that happened to one board, as written to {@code board.events}, keyed by {@link #boardId()}. Each kind
 * mirrors its schema, {@code schemas/board.<kind>.v1.json}.
 */
public sealed interface BoardEvent {

    /** Hash of the event's content, so a resent event has the same id. */
    String eventId();

    String boardId();

    Instant at();

    /**
     * The board's checks kept failing, so its jobs are frozen until it recovers.
     *
     * @param at the time of the failed check that made it unreachable
     * @param since the time of the first failed check in the run
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Unreachable(String eventId, String boardId, Instant at, Instant since) implements BoardEvent {

        public Unreachable {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(at, "at");
            Objects.requireNonNull(since, "since");
        }

        @JsonProperty
        public String type() {
            return "board.unreachable";
        }

        @JsonProperty
        public int schema() {
            return 1;
        }
    }

    /** An unreachable board answered again; {@code at} is the time of that first good check. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Recovered(String eventId, String boardId, Instant at) implements BoardEvent {

        public Recovered {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(at, "at");
        }

        @JsonProperty
        public String type() {
            return "board.recovered";
        }

        @JsonProperty
        public int schema() {
            return 1;
        }
    }

    /** The board was retired by hand, so its jobs close with {@link CloseReason#BOARD_RETIRED}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Retired(String eventId, String boardId, Instant at) implements BoardEvent {

        public Retired {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(boardId, "boardId");
            Objects.requireNonNull(at, "at");
        }

        @JsonProperty
        public String type() {
            return "board.retired";
        }

        @JsonProperty
        public int schema() {
            return 1;
        }
    }
}
