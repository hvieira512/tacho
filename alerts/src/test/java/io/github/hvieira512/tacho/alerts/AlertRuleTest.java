package io.github.hvieira512.tacho.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class AlertRuleTest {

    private static final Instant T = Instant.parse("2026-12-30T12:00:00Z");
    private static final JobFacts FACTS =
            new JobFacts("1", "Backend Engineer", "https://example.com/1", List.of("Porto"), WorkMode.HYBRID, "sha256:00");
    private static final Function<JobReopened, Instant> NEVER_ASKED = e -> {
        throw new AssertionError("closedAt asked for " + e);
    };
    private static final AlertProfile PROFILE = profile(Set.of());

    @Test
    void a_posted_job_is_news() {
        assertTrue(AlertRule.isNews(new JobPosted("e", "j", "b", "c", "s", 1, T, null, FACTS), NEVER_ASKED));
    }

    @Test
    void discovered_and_closed_jobs_are_never_news() {
        assertFalse(AlertRule.isNews(new JobDiscovered("e", "j", "b", "c", "s", 1, T, null, FACTS), NEVER_ASKED));
        assertFalse(AlertRule.isNews(
                new JobClosed("e", "j", "b", "c", "s", 2, T, CloseReason.VANISHED, T, T), NEVER_ASKED));
    }

    @Test
    void a_change_only_to_the_description_is_not_news_but_any_other_change_is() {
        var description = new JobChanged.Change("sha256:00", "sha256:01", FactSource.FEED);
        var title = new JobChanged.Change("Engineer", "Backend Engineer", FactSource.FEED);

        assertFalse(AlertRule.isNews(changed(Map.of("descriptionFingerprint", description)), NEVER_ASKED));
        assertTrue(AlertRule.isNews(changed(Map.of("title", title)), NEVER_ASKED));
        assertTrue(AlertRule.isNews(changed(Map.of("title", title, "descriptionFingerprint", description)), NEVER_ASKED));
    }

    @Test
    void a_reopen_within_24_hours_of_its_close_is_not_news() {
        var reopen = new JobReopened("e", "j", "b", "c", "s", 3, T, null, FACTS);

        assertFalse(AlertRule.isNews(reopen, e -> T.minus(Duration.ofHours(23).plusMinutes(59))));
        assertTrue(AlertRule.isNews(reopen, e -> T.minus(Duration.ofHours(24))));
        assertTrue(AlertRule.isNews(reopen, e -> T.minus(Duration.ofDays(3))));
    }

    @Test
    void a_matching_job_alerts_with_the_reasons_it_matches() {
        var job = new AlertRule.Job("sofico", "Backend Engineer", List.of("Porto"), WorkMode.HYBRID, true);

        assertEquals(Optional.of(List.of("title has \"engineer\"", "in Porto")), AlertRule.reasons(job, PROFILE));
    }

    @Test
    void a_job_that_does_not_match_never_alerts() {
        var job = new AlertRule.Job("sofico", "Office Manager", List.of("Porto"), WorkMode.HYBRID, true);

        assertEquals(Optional.empty(), AlertRule.reasons(job, PROFILE));
    }

    @Test
    void a_muted_company_never_alerts_even_when_its_job_matches() {
        var job = new AlertRule.Job("sofico", "Backend Engineer", List.of("Porto"), WorkMode.HYBRID, true);

        assertEquals(Optional.empty(), AlertRule.reasons(job, profile(Set.of("sofico"))));
    }

    @Test
    void a_job_closed_since_the_event_never_alerts() {
        var job = new AlertRule.Job("sofico", "Backend Engineer", List.of("Porto"), WorkMode.HYBRID, false);

        assertEquals(Optional.empty(), AlertRule.reasons(job, PROFILE));
    }

    private static JobChanged changed(Map<String, JobChanged.Change> changes) {
        return new JobChanged("e", "j", "b", "c", "s", 2, T, changes);
    }

    static AlertProfile profile(Set<String> muted) {
        return new AlertProfile(7, new Filters(List.of("engineer"), List.of(), Set.of(), List.of("Porto")), muted,
                LocalTime.of(23, 0), LocalTime.of(8, 0), Duration.ofMinutes(10));
    }
}
