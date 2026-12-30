package io.github.hvieira512.tacho.projector;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The date a job is shown as posted. */
final class PostedAt {

    private static final Logger log = LoggerFactory.getLogger(PostedAt.class);
    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

    private PostedAt() {}

    /**
     * The site's own date when it gives one, else when Tacho first saw the job. A plain date means the start of
     * that day in Lisbon, where Tacho's user is. A date in neither form falls back to the first sighting with a
     * warning: one odd date from a site must not halt the whole read model.
     */
    static Instant of(String sourceDate, Instant detectedAt) {
        if (sourceDate == null) return detectedAt;
        try {
            if (sourceDate.length() == "2026-12-30".length()) {
                return LocalDate.parse(sourceDate).atStartOfDay(LISBON).toInstant();
            }
            return OffsetDateTime.parse(sourceDate).toInstant();
        } catch (DateTimeParseException e) {
            log.warn("Can't read site date '{}', using when Tacho first saw the job instead", sourceDate);
            return detectedAt;
        }
    }
}
