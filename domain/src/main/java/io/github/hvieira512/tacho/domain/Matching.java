package io.github.hvieira512.tacho.domain;

import io.github.hvieira512.tacho.events.WorkMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Whether a job fits Hugo's filters, and why. The only place in Tacho that decides. Pure, and worked out whenever
 * jobs are read, never stored: events describe the market, never Hugo.
 *
 * <p>Words are compared whole, ignoring case, accents and punctuation: "full stack" finds "Full-Stack", "lisboa"
 * finds "Lisboa, Portugal", but "java" doesn't find "JavaScript". {@code +} and {@code #} count as letters, so
 * "C++" and "C#" stay keywords of their own. The feed gives only title, places and work mode,
 * so those are all the filters look at; stack and seniority come with the description parser.
 */
public final class Matching {

    private static final String REMOTE = " remote ";

    private Matching() {}

    /** The filters of the profile. An empty list or set is no filter: every job passes it. */
    public record Filters(List<String> titleKeywords, List<String> excludedKeywords, Set<WorkMode> workModes,
                          List<String> places) {
        public Filters {
            titleKeywords = List.copyOf(titleKeywords);
            excludedKeywords = List.copyOf(excludedKeywords);
            workModes = Set.copyOf(workModes);
            places = List.copyOf(places);
        }
    }

    /**
     * @param reasons why it matches, or every filter it fails; short English text for the screens
     */
    public record Match(boolean matches, List<String> reasons) {
        public Match {
            reasons = List.copyOf(reasons);
        }
    }

    public static Match match(String title, List<String> locations, WorkMode workMode, Filters filters) {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(locations, "locations");
        Objects.requireNonNull(workMode, "workMode");
        var passed = new ArrayList<String>();
        var failed = new ArrayList<String>();
        String normalTitle = words(title);

        firstFound(filters.excludedKeywords(), normalTitle)
                .ifPresent(word -> failed.add("title has excluded \"" + word + "\""));

        if (!filters.titleKeywords().isEmpty()) {
            firstFound(filters.titleKeywords(), normalTitle).ifPresentOrElse(
                    word -> passed.add("title has \"" + word + "\""),
                    () -> failed.add("title has none of the keywords"));
        }

        // Unknown is never held against a job: the posting just didn't say.
        if (!filters.workModes().isEmpty() && workMode != WorkMode.UNKNOWN) {
            if (filters.workModes().contains(workMode)) {
                passed.add(workMode.wireName() + " work");
            } else {
                failed.add(workMode.wireName() + " work not wanted");
            }
        }

        if (!filters.places().isEmpty()) {
            place(locations, filters.places()).ifPresentOrElse(passed::add,
                    () -> failed.add("no place matches"));
        }

        return failed.isEmpty() ? new Match(true, passed) : new Match(false, failed);
    }

    /**
     * Why the places pass, if they do. A job with several places passes if any one does. Remote jobs follow the same
     * rule: a remote role listed for another country usually requires living there, so "Brazil (Remote)" is
     * outside and "Portugal (Remote)" inside. The place "Remote" matches only a location that is just "Remote".
     */
    private static Optional<String> place(List<String> locations, List<String> places) {
        for (String location : locations) {
            String normalLocation = words(location);
            boolean found = places.stream().map(Matching::words).anyMatch(place -> place.equals(REMOTE)
                    ? normalLocation.equals(REMOTE)
                    : !place.isBlank() && normalLocation.contains(place));
            if (found) {
                return Optional.of("in " + location);
            }
        }
        // A posting that names no place is unclear, not outside: hiding it could hide a job that fits.
        return locations.isEmpty() ? Optional.of("location unclear") : Optional.empty();
    }

    /** The first of the words found whole in the text, as the profile spells it. */
    private static Optional<String> firstFound(List<String> wanted, String normalText) {
        return wanted.stream()
                .filter(word -> !words(word).isBlank() && normalText.contains(words(word)))
                .findFirst();
    }

    /**
     * Lower case, no accents, every run of characters other than letters, digits, + and # one space, with a space at each end, so a
     * plain {@code contains} only finds whole words.
     */
    private static String words(String text) {
        String noAccents = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return " " + noAccents.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}+#]+", " ").strip() + " ";
    }
}
