package io.github.hvieira512.tacho.projector;

import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a job's timeline shows for one event: its version, when Tacho detected it, and a short English summary. */
record TimelineEntry(int version, Instant detectedAt, String summary) {

    // How a fact name from job.facts reads in a sentence; a name not listed here reads as itself.
    private static final Map<String, String> FACT_NAMES = Map.of(
            "descriptionFingerprint", "description",
            "workMode", "work mode",
            "url", "link",
            "siteJobId", "site id");

    static TimelineEntry of(JobEvent event) {
        return switch (event) {
            case JobPosted e -> new TimelineEntry(e.version(), e.detectedAt(), "posted");
            case JobDiscovered e -> new TimelineEntry(e.version(), e.detectedAt(), "discovered");
            case JobChanged e -> new TimelineEntry(e.version(), e.detectedAt(), changed(e));
            case JobClosed e -> new TimelineEntry(e.version(), e.detectedAt(),
                    "closed: " + e.reason().wireName().replace('_', ' '));
            case JobReopened e -> new TimelineEntry(e.version(), e.detectedAt(), "reopened");
        };
    }

    /** "title changed", "title and locations changed"; a description-only change is "description updated". */
    private static String changed(JobChanged event) {
        if (event.changes().keySet().equals(Set.of("descriptionFingerprint"))) {
            return "description updated";
        }
        // The keys are sorted, so the same change always reads the same way.
        List<String> names = event.changes().keySet().stream().map(name -> FACT_NAMES.getOrDefault(name, name)).toList();
        String joined = names.size() == 1
                ? names.getFirst()
                : String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
        return joined + " changed";
    }
}
