package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Why a job closed: it vanished from complete checks, or its board was retired by hand. */
public enum CloseReason {
    VANISHED, BOARD_RETIRED, UNKNOWN;

    @JsonValue
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** A value this reader doesn't know, from a newer writer, reads as UNKNOWN instead of failing the message. */
    @JsonCreator
    public static CloseReason fromWireName(String wireName) {
        for (CloseReason value : values()) {
            if (value.wireName().equals(wireName)) {
                return value;
            }
        }
        return UNKNOWN;
    }
}
