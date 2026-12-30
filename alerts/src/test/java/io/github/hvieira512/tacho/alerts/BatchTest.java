package io.github.hvieira512.tacho.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchTest {

    // Quiet hours 23:00 to 08:00 and a 10-minute merge window.
    private static final AlertProfile PROFILE = AlertRuleTest.profile(Set.of());

    @Test
    void quiet_hours_over_midnight_follow_lisbon_time() {
        LocalTime start = LocalTime.of(23, 0);
        LocalTime end = LocalTime.of(8, 0);

        // Winter: Lisbon is UTC.
        assertTrue(Batch.quiet(Instant.parse("2026-12-30T23:00:00Z"), start, end));
        assertTrue(Batch.quiet(Instant.parse("2026-12-31T07:59:00Z"), start, end));
        assertFalse(Batch.quiet(Instant.parse("2026-12-31T08:00:00Z"), start, end));
        assertFalse(Batch.quiet(Instant.parse("2026-12-30T22:59:00Z"), start, end));
        // Summer: Lisbon is UTC+1, so 22:30 UTC is already 23:30 there, and 07:30 UTC is 08:30.
        assertTrue(Batch.quiet(Instant.parse("2026-07-20T22:30:00Z"), start, end));
        assertFalse(Batch.quiet(Instant.parse("2026-07-21T07:30:00Z"), start, end));
    }

    @Test
    void quiet_hours_within_one_day_and_none_when_start_equals_end() {
        Instant oneThirty = Instant.parse("2026-12-30T13:30:00Z");

        assertTrue(Batch.quiet(oneThirty, LocalTime.of(13, 0), LocalTime.of(14, 0)));
        assertFalse(Batch.quiet(oneThirty, LocalTime.of(14, 0), LocalTime.of(15, 0)));
        assertFalse(Batch.quiet(oneThirty, LocalTime.of(13, 30), LocalTime.of(13, 30)));
    }

    @Test
    void alerts_wait_a_merge_window_from_the_oldest_then_go_together() {
        List<Batch.Pending> pending = List.of(
                pending("e1", "j1", "Backend Engineer", "2026-12-30T12:00:00Z"),
                pending("e2", "j2", "Data Engineer", "2026-12-30T12:07:00Z"));

        assertFalse(Batch.due(pending, Instant.parse("2026-12-30T12:09:59Z"), PROFILE));
        assertTrue(Batch.due(pending, Instant.parse("2026-12-30T12:10:00Z"), PROFILE));
        assertFalse(Batch.due(List.of(), Instant.parse("2026-12-30T12:10:00Z"), PROFILE));
    }

    @Test
    void quiet_hours_hold_alerts_until_they_end() {
        List<Batch.Pending> pending = List.of(pending("e1", "j1", "Backend Engineer", "2026-12-30T23:30:00Z"));

        assertFalse(Batch.due(pending, Instant.parse("2026-12-31T03:00:00Z"), PROFILE));
        assertTrue(Batch.due(pending, Instant.parse("2026-12-31T08:00:00Z"), PROFILE));
    }

    @Test
    void several_jobs_become_one_push_with_a_count_and_the_newest_title() {
        Batch.Push push = Batch.push(List.of(
                pending("e1", "j1", "Backend Engineer", "2026-12-30T12:00:00Z"),
                pending("e3", "j3", "Platform Engineer", "2026-12-30T12:08:00Z"),
                pending("e2", "j2", "Data Engineer", "2026-12-30T12:07:00Z")));

        assertEquals(new Batch.Push("3 new matching jobs", "Newest: Platform Engineer", "/"), push);
    }

    @Test
    void one_job_opens_its_page_even_with_two_events() {
        Batch.Push push = Batch.push(List.of(
                pending("e1", "greenhouse:sofico:1", "Engineer", "2026-12-30T12:00:00Z"),
                pending("e2", "greenhouse:sofico:1", "Backend Engineer", "2026-12-30T12:05:00Z")));

        assertEquals(new Batch.Push("New matching job", "Backend Engineer", "/#/jobs/greenhouse%3Asofico%3A1"), push);
    }

    private static Batch.Pending pending(String eventId, String jobId, String title, String createdAt) {
        return new Batch.Pending(eventId, jobId, "sofico", title, Instant.parse(createdAt));
    }
}
