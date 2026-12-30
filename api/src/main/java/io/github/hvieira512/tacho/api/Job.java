package io.github.hvieira512.tacho.api;

import io.github.hvieira512.tacho.domain.Matching;
import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.events.WorkMode;
import java.time.Instant;
import java.util.List;

/** One job as {@code openapi.yaml} describes it; the field names are the JSON names. */
record Job(
        String jobId,
        String title,
        String companyName,
        String url,
        List<String> locations,
        String workMode,
        Instant postedAt) {

    boolean matches(Filters filters) {
        return Matching.match(title, locations, WorkMode.fromWireName(workMode), filters).matches();
    }
}
