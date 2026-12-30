package io.github.hvieira512.tacho.projector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class TimelineEntryTest {

    private static final Instant AT = Instant.parse("2026-12-30T09:40:00Z");

    @Test
    void oneChangedFact() {
        assertEquals("title changed", summaryOfChange("title"));
    }

    @Test
    void severalChangedFactsReadAsAListInNameOrder() {
        assertEquals("locations and title changed",
                summaryOfChange("title", "locations"));
        assertEquals("description, link and work mode changed",
                summaryOfChange("workMode", "url", "descriptionFingerprint"));
    }

    @Test
    void aDescriptionOnlyChangeIsAnUpdate() {
        assertEquals("description updated", summaryOfChange("descriptionFingerprint"));
    }

    @Test
    void aCloseSaysWhy() {
        var closed = new JobClosed("e", "j", "b", "c", null, 2, AT, CloseReason.BOARD_RETIRED, AT, AT);

        assertEquals("closed: board retired", TimelineEntry.of(closed).summary());
    }

    private static String summaryOfChange(String... facts) {
        Map<String, JobChanged.Change> changes = Stream.of(facts)
                .collect(Collectors.toMap(f -> f, f -> new JobChanged.Change("before", "after", FactSource.FEED)));
        return TimelineEntry.of(new JobChanged("e", "j", "b", "c", "s", 2, AT, changes)).summary();
    }
}
