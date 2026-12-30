package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

/** Where a fact came from: a field the career site gives (feed), or Tacho's parser reading the text (read). */
public enum FactSource {
    FEED, READ, UNKNOWN;

    @JsonValue
    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** A value this reader doesn't know, from a newer writer, reads as UNKNOWN instead of failing the message. */
    @JsonCreator
    public static FactSource fromWireName(String wireName) {
        for (FactSource value : values()) {
            if (value.wireName().equals(wireName)) {
                return value;
            }
        }
        return UNKNOWN;
    }
}
