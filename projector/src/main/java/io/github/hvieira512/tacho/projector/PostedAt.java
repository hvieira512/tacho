package io.github.hvieira512.tacho.projector;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** The date a job is shown as posted. */
final class PostedAt {

    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

    private PostedAt() {}

    /**
     * The site's own date when it gives one, else when Tacho first saw the job. A plain date means the start of
     * that day in Lisbon, where Tacho's user is. A date that is neither form throws: better a stopped projector
     * than a wrong date shown quietly.
     */
    static Instant of(String sourceDate, Instant detectedAt) {
        if (sourceDate == null) return detectedAt;
        if (sourceDate.length() == "2026-12-30".length()) {
            return LocalDate.parse(sourceDate).atStartOfDay(LISBON).toInstant();
        }
        return OffsetDateTime.parse(sourceDate).toInstant();
    }
}
