package io.github.hvieira512.tacho.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** What a career site says about one job. Mirrors {@code schemas/job.facts.v1.json}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JobFacts(
        String siteJobId,
        String title,
        String url,
        List<String> locations,
        WorkMode workMode,
        String descriptionFingerprint) {

    public JobFacts {
        locations = List.copyOf(locations);
    }
}
