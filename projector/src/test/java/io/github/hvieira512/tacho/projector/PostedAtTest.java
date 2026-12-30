package io.github.hvieira512.tacho.projector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;

class PostedAtTest {

    private static final Instant DETECTED = Instant.parse("2026-12-30T09:40:00Z");

    @Test
    void aMomentFromTheSiteIsUsedAsIs() {
        assertEquals(Instant.parse("2026-12-29T21:05:00Z"), PostedAt.of("2026-12-29T16:05:00-05:00", DETECTED));
    }

    @Test
    void aPlainDateIsTheStartOfThatDayInLisbon() {
        assertEquals(Instant.parse("2026-12-29T00:00:00Z"), PostedAt.of("2026-12-29", DETECTED)); // winter: UTC+0
        assertEquals(Instant.parse("2026-07-14T23:00:00Z"), PostedAt.of("2026-07-15", DETECTED)); // summer: UTC+1
    }

    @Test
    void withoutASiteDateItIsWhenTachoFirstSawTheJob() {
        assertEquals(DETECTED, PostedAt.of(null, DETECTED));
    }

    @Test
    void anythingElseFailsLoudly() {
        assertThrows(DateTimeParseException.class, () -> PostedAt.of("yesterday", DETECTED));
    }
}
