package io.github.hvieira512.tacho.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.domain.Matching.Match;
import io.github.hvieira512.tacho.events.WorkMode;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MatchingTest {

    private static final Filters SOFTWARE_IN_PORTUGAL_OR_REMOTE = new Filters(
            List.of("engineer", "developer", "full stack"),
            List.of("sales"),
            Set.of(WorkMode.REMOTE, WorkMode.HYBRID, WorkMode.ONSITE),
            List.of("Portugal", "Porto", "Lisboa", "Remote"));

    private static final Filters NO_FILTERS = new Filters(List.of(), List.of(), Set.of(), List.of());

    private static Match match(String title, List<String> locations, WorkMode workMode) {
        return Matching.match(title, locations, workMode, SOFTWARE_IN_PORTUGAL_OR_REMOTE);
    }

    @Test
    void a_software_job_in_portugal_matches_with_its_reasons() {
        assertEquals(new Match(true, List.of("title has \"engineer\"", "hybrid work", "in Porto, Portugal")),
                match("Backend Engineer", List.of("Porto, Portugal"), WorkMode.HYBRID));
    }

    @Test
    void a_title_without_any_keyword_does_not_match() {
        assertEquals(new Match(false, List.of("title has none of the keywords")),
                match("Office Manager", List.of("Porto"), WorkMode.ONSITE));
    }

    @Test
    void keywords_ignore_case_accents_and_punctuation() {
        var filters = new Filters(List.of("Programador", "full stack"), List.of(), Set.of(), List.of("Évora"));

        assertEquals(true, Matching.match("PROGRAMADOR(A) Júnior", List.of("evora"), WorkMode.ONSITE, filters).matches());
        assertEquals(true, Matching.match("Full-Stack Dev", List.of("ÉVORA"), WorkMode.ONSITE, filters).matches());
    }

    @Test
    void keywords_match_whole_words_only() {
        var filters = new Filters(List.of("java"), List.of(), Set.of(), List.of());

        assertEquals(false, Matching.match("JavaScript Developer", List.of(), WorkMode.REMOTE, filters).matches());
        assertEquals(true, Matching.match("Java Developer", List.of(), WorkMode.REMOTE, filters).matches());
    }

    @Test
    void an_excluded_keyword_hides_a_job_that_otherwise_matches() {
        assertEquals(new Match(false, List.of("title has excluded \"sales\"")),
                match("Sales Engineer", List.of("Lisboa"), WorkMode.ONSITE));
    }

    @Test
    void a_work_mode_not_wanted_hides_the_job() {
        var onlyRemote = new Filters(List.of(), List.of(), Set.of(WorkMode.REMOTE), List.of());

        assertEquals(new Match(false, List.of("onsite work not wanted")),
                Matching.match("Engineer", List.of("Porto"), WorkMode.ONSITE, onlyRemote));
    }

    @Test
    void an_unknown_work_mode_is_never_held_against_a_job() {
        var onlyRemote = new Filters(List.of(), List.of(), Set.of(WorkMode.REMOTE), List.of());

        assertEquals(true, Matching.match("Engineer", List.of("Porto"), WorkMode.UNKNOWN, onlyRemote).matches());
    }

    @Test
    void a_job_with_several_places_matches_if_any_one_does() {
        assertEquals(new Match(true, List.of("title has \"engineer\"", "onsite work", "in Lisboa")),
                match("Engineer", List.of("Madrid", "Lisboa"), WorkMode.ONSITE));
    }

    @Test
    void a_job_whose_places_are_all_elsewhere_does_not_match() {
        assertEquals(new Match(false, List.of("no place matches")),
                match("Engineer", List.of("Madrid", "Berlin"), WorkMode.HYBRID));
    }

    @Test
    void a_remote_job_must_still_be_in_one_of_the_places() {
        assertEquals(new Match(false, List.of("no place matches")),
                match("Engineer", List.of("Brazil (Remote)"), WorkMode.REMOTE));
        assertEquals(new Match(true, List.of("title has \"engineer\"", "remote work", "in Portugal (Remote)")),
                match("Engineer", List.of("Portugal (Remote)"), WorkMode.REMOTE));
    }

    @Test
    void the_place_remote_matches_only_a_location_that_is_just_remote() {
        assertEquals(true, match("Engineer", List.of("Remote"), WorkMode.REMOTE).matches());
        assertEquals(false, match("Engineer", List.of("Remote - US"), WorkMode.REMOTE).matches());
    }

    @Test
    void plus_and_hash_are_part_of_a_word() {
        var filters = new Filters(List.of("C++", "C#"), List.of(), Set.of(), List.of());

        assertEquals(true, Matching.match("C++ Developer", List.of(), WorkMode.ONSITE, filters).matches());
        assertEquals(true, Matching.match("C# Engineer", List.of(), WorkMode.ONSITE, filters).matches());
        assertEquals(false, Matching.match("C Developer", List.of(), WorkMode.ONSITE, filters).matches());
    }

    @Test
    void a_job_that_names_no_place_is_unclear_not_hidden() {
        assertEquals(new Match(true, List.of("title has \"engineer\"", "location unclear")),
                match("Engineer", List.of(), WorkMode.UNKNOWN));
    }

    @Test
    void every_failed_filter_is_a_reason() {
        assertEquals(new Match(false, List.of("title has excluded \"sales\"", "title has none of the keywords",
                        "no place matches")),
                match("Sales Manager", List.of("Madrid"), WorkMode.ONSITE));
    }

    @Test
    void empty_filters_let_every_job_through() {
        assertEquals(new Match(true, List.of()), Matching.match("Anything", List.of("Anywhere"), WorkMode.ONSITE, NO_FILTERS));
    }
}
