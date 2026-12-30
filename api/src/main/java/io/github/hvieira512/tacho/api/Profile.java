package io.github.hvieira512.tacho.api;

import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.events.WorkMode;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The profile as {@code openapi.yaml} describes it. Checked when Jackson builds it, so a PUT with a bad body is a
 * 400 before any SQL runs.
 */
record Profile(
        Integer version,
        List<String> titleKeywords,
        List<String> excludedKeywords,
        List<String> workModes,
        List<String> places,
        List<String> mutedCompanyIds,
        QuietHours quietHours,
        Integer mergeWindowMinutes) {

    private static final Set<String> WORK_MODES = Set.of("remote", "hybrid", "onsite");

    Profile {
        Objects.requireNonNull(version, "version");
        // copyOf also refuses a null inside the list.
        titleKeywords = List.copyOf(Objects.requireNonNull(titleKeywords, "titleKeywords"));
        excludedKeywords = List.copyOf(Objects.requireNonNull(excludedKeywords, "excludedKeywords"));
        workModes = List.copyOf(Objects.requireNonNull(workModes, "workModes"));
        places = List.copyOf(Objects.requireNonNull(places, "places"));
        mutedCompanyIds = List.copyOf(Objects.requireNonNull(mutedCompanyIds, "mutedCompanyIds"));
        Objects.requireNonNull(quietHours, "quietHours");
        Objects.requireNonNull(mergeWindowMinutes, "mergeWindowMinutes");
        if (!WORK_MODES.containsAll(workModes) || Set.copyOf(workModes).size() != workModes.size()) {
            throw new IllegalArgumentException("workModes: each of remote, hybrid, onsite at most once");
        }
        if (mergeWindowMinutes < 0 || mergeWindowMinutes > 1440) {
            throw new IllegalArgumentException("mergeWindowMinutes: 0 to 1440");
        }
    }

    Filters filters() {
        return new Filters(titleKeywords, excludedKeywords,
                workModes.stream().map(WorkMode::fromWireName).collect(Collectors.toSet()), places);
    }

    /** Europe/Lisbon wall-clock times, "HH:MM". */
    record QuietHours(String start, String end) {

        private static final Pattern TIME = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

        QuietHours {
            if (start == null || end == null || !TIME.matcher(start).matches() || !TIME.matcher(end).matches()) {
                throw new IllegalArgumentException("quietHours: start and end as HH:MM");
            }
        }
    }
}
