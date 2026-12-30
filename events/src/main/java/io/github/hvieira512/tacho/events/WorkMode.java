package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum WorkMode {
    REMOTE, HYBRID, ONSITE, UNKNOWN;

    @JsonValue
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** A value this reader doesn't know, from a newer writer, reads as UNKNOWN instead of failing the message. */
    @JsonCreator
    public static WorkMode fromWireName(String wireName) {
        for (WorkMode mode : values()) {
            if (mode.wireName().equals(wireName)) {
                return mode;
            }
        }
        return UNKNOWN;
    }
}
