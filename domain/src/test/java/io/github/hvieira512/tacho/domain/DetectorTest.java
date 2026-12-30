package io.github.hvieira512.tacho.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.hvieira512.tacho.domain.Detector.Detection;
import io.github.hvieira512.tacho.events.BoardEvent;
import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.BoardState;
import io.github.hvieira512.tacho.events.BoardStatus;
import io.github.hvieira512.tacho.events.BoardState.KnownJob;
import io.github.hvieira512.tacho.events.CloseReason;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DetectorTest {

    private static final String BOARD = "greenhouse:riskified";
    private static final Instant NINE_FORTY = Instant.parse("2026-12-30T09:40:00Z");

    @Test
    void first_check_discovers_every_job_and_remembers_them() {
        Detection detection = Detector.firstCheck(full("s1", job("1", "Backend Engineer"), job("2", "Data Engineer")));

        assertEquals(List.of("greenhouse:riskified:1", "greenhouse:riskified:2"), jobIds(detection.events()));
        detection.events().forEach(event -> assertInstanceOf(JobDiscovered.class, event));
        JobDiscovered first = (JobDiscovered) detection.events().getFirst();
        assertEquals("riskified", first.companyId());
        assertEquals("s1", first.snapshotId());
        assertEquals(1, first.version());
        assertEquals(NINE_FORTY, first.detectedAt());
        assertEquals(List.of("greenhouse:riskified:1", "greenhouse:riskified:2"), detection.state().jobIds());
        assertEquals(KnownJob.seen(1, job("2", "Data Engineer").facts(), NINE_FORTY), detection.state().jobs().get("greenhouse:riskified:2"));
    }

    @Test
    void a_job_not_seen_before_is_posted() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Backend Engineer"), job("2", "Data Engineer")));

        assertEquals(List.of("greenhouse:riskified:2"), jobIds(detection.events()));
        assertInstanceOf(JobPosted.class, detection.events().getFirst());
        assertEquals(List.of("greenhouse:riskified:1", "greenhouse:riskified:2"), detection.state().jobIds());
    }

    @Test
    void a_job_that_vanished_and_came_back_is_not_posted_again() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();
        BoardState afterVanishing = Detector.check(previous, full("s2")).state();

        assertEquals(List.of(), Detector.check(afterVanishing, full("s3", job("1", "Backend Engineer"))).events());
    }

    @Test
    void unchanged_marker_gives_nothing_and_keeps_the_state() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(previous, new BoardSnapshot.Unchanged("s2", BOARD, NINE_FORTY, "s1"));

        assertEquals(List.of(), detection.events());
        assertEquals(previous, detection.state());
    }

    @Test
    void the_same_snapshot_gives_the_same_events_with_the_same_ids() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();
        BoardSnapshot.Full snapshot = full("s2", job("2", "Data Engineer"));

        assertEquals(Detector.check(previous, snapshot).events(), Detector.check(previous, snapshot).events());
    }

    @Test
    void reapplying_a_snapshot_to_the_state_it_produced_gives_nothing() {
        BoardSnapshot.Full snapshot = full("s1", job("1", "Backend Engineer"));
        Detection first = Detector.firstCheck(snapshot);

        Detection again = Detector.check(first.state(), snapshot);

        assertEquals(List.of(), again.events());
        assertEquals(first.state(), again.state());
    }

    @Test
    void a_job_listed_twice_in_one_snapshot_gives_one_event() {
        Detection detection = Detector.firstCheck(full("s1", job("1", "Backend Engineer"), job("1", "Backend Engineer")));

        assertEquals(1, detection.events().size());
    }

    @Test
    void event_id_depends_on_the_content() {
        BoardState previous = Detector.firstCheck(full("s1")).state();

        String backend = Detector.check(previous, full("s2", job("1", "Backend Engineer"))).events().getFirst().eventId();
        String renamed = Detector.check(previous, full("s2", job("1", "Platform Engineer"))).events().getFirst().eventId();
        String otherSnapshot = Detector.check(previous, full("s3", job("1", "Backend Engineer"))).events().getFirst().eventId();

        assertNotEquals(backend, renamed);
        assertNotEquals(backend, otherSnapshot);
    }

    @Test
    void after_an_incomplete_first_check_jobs_are_discovered_until_a_complete_one() {
        Detection partial = Detector.firstCheck(incomplete("s1", job("1", "Backend Engineer")));
        assertEquals(false, partial.state().baselined());

        Detection complete = Detector.check(partial.state(), full("s2", job("1", "Backend Engineer"), job("2", "Data Engineer")));
        assertEquals(List.of("greenhouse:riskified:2"), jobIds(complete.events()));
        assertInstanceOf(JobDiscovered.class, complete.events().getFirst());
        assertEquals(true, complete.state().baselined());

        Detection later = Detector.check(complete.state(), incomplete("s3", job("3", "Platform Engineer")));
        assertInstanceOf(JobPosted.class, later.events().getFirst());
        assertEquals(true, later.state().baselined());
    }

    @Test
    void a_missing_site_date_hashes_differently_from_any_date() {
        BoardState previous = Detector.firstCheck(full("s1")).state();
        var dated = new BoardSnapshot.Job("2026-12-29", job("1", "Backend Engineer").facts());
        var undated = new BoardSnapshot.Job(null, job("1", "Backend Engineer").facts());

        assertNotEquals(Detector.check(previous, full("s2", dated)).events().getFirst().eventId(),
                Detector.check(previous, full("s2", undated)).events().getFirst().eventId());
    }

    @Test
    void a_changed_title_gives_job_changed_with_only_the_title() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Senior Backend Engineer")));

        JobChanged changed = assertInstanceOf(JobChanged.class, detection.events().getFirst());
        assertEquals(1, detection.events().size());
        assertEquals("greenhouse:riskified:1", changed.jobId());
        assertEquals("riskified", changed.companyId());
        assertEquals("s2", changed.snapshotId());
        assertEquals(2, changed.version());
        assertEquals(NINE_FORTY, changed.detectedAt());
        assertEquals(Map.of("title", new JobChanged.Change("Backend Engineer", "Senior Backend Engineer", FactSource.FEED)),
                changed.changes());
        assertEquals(KnownJob.seen(2, job("1", "Senior Backend Engineer").facts(), NINE_FORTY),
                detection.state().jobs().get("greenhouse:riskified:1"));
    }

    @Test
    void versions_keep_going_up_with_each_change() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();
        BoardState second = Detector.check(previous, full("s2", job("1", "Senior Backend Engineer"))).state();

        Detection third = Detector.check(second, full("s3", job("1", "Lead Backend Engineer")));

        assertEquals(3, ((JobChanged) third.events().getFirst()).version());
        assertEquals("Senior Backend Engineer", ((JobChanged) third.events().getFirst()).changes().get("title").before());
    }

    @Test
    void the_same_locations_in_another_order_are_not_a_change() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer", List.of("Lisbon", "Porto"), "sha256:ab"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Backend Engineer", List.of("Porto", "Lisbon"), "sha256:ab")));

        assertEquals(List.of(), detection.events());
        assertEquals(previous.jobs(), detection.state().jobs());
    }

    @Test
    void a_repeated_location_is_not_a_change() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer", List.of("Lisbon"), "sha256:ab"))).state();

        assertEquals(List.of(), Detector.check(previous, full("s2", job("1", "Backend Engineer", List.of("Lisbon", "Lisbon"), "sha256:ab"))).events());
    }

    @Test
    void a_known_job_listed_twice_with_different_titles_changes_once_from_the_first() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Senior Backend Engineer"), job("1", "Lead Backend Engineer")));

        assertEquals(1, detection.events().size());
        assertEquals("Senior Backend Engineer", ((JobChanged) detection.events().getFirst()).changes().get("title").after());
    }

    @Test
    void a_new_location_is_a_change_with_both_lists() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer", List.of("Lisbon"), "sha256:ab"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Backend Engineer", List.of("Porto", "Lisbon"), "sha256:ab")));

        assertEquals(Map.of("locations", new JobChanged.Change(List.of("Lisbon"), List.of("Porto", "Lisbon"), FactSource.FEED)),
                ((JobChanged) detection.events().getFirst()).changes());
    }

    @Test
    void a_description_only_change_carries_only_the_fingerprint() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer", List.of("Lisbon"), "sha256:ab"))).state();

        Detection detection = Detector.check(previous, full("s2", job("1", "Backend Engineer", List.of("Lisbon"), "sha256:cd")));

        assertEquals(Map.of("descriptionFingerprint", new JobChanged.Change("sha256:ab", "sha256:cd", FactSource.FEED)),
                ((JobChanged) detection.events().getFirst()).changes());
    }

    @Test
    void an_incomplete_snapshot_can_change_a_job() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"), job("2", "Data Engineer"))).state();

        Detection detection = Detector.check(previous, incomplete("s2", job("1", "Senior Backend Engineer")));

        assertEquals(List.of("greenhouse:riskified:1"), jobIds(detection.events()));
        assertInstanceOf(JobChanged.class, detection.events().getFirst());
    }

    @Test
    void replaying_a_change_gives_the_same_event_id_and_the_id_depends_on_the_change() {
        BoardState previous = Detector.firstCheck(full("s1", job("1", "Backend Engineer"))).state();
        BoardSnapshot.Full snapshot = full("s2", job("1", "Senior Backend Engineer"));

        String id = Detector.check(previous, snapshot).events().getFirst().eventId();

        assertEquals(id, Detector.check(previous, snapshot).events().getFirst().eventId());
        assertNotEquals(id, Detector.check(previous, full("s2", job("1", "Lead Backend Engineer"))).events().getFirst().eventId());
        assertNotEquals(id, Detector.check(previous, full("s3", job("1", "Senior Backend Engineer"))).events().getFirst().eventId());
    }

    @Test
    void a_job_known_without_facts_takes_the_next_snapshot_as_its_baseline() {
        // A state written before facts were kept.
        BoardState withoutFacts = new BoardState(BOARD, true, List.of("greenhouse:riskified:1"), Map.of());

        Detection baseline = Detector.check(withoutFacts, full("s2", job("1", "Backend Engineer")));
        assertEquals(List.of(), baseline.events());
        assertEquals(KnownJob.seen(1, job("1", "Backend Engineer").facts(), NINE_FORTY), baseline.state().jobs().get("greenhouse:riskified:1"));

        Detection change = Detector.check(baseline.state(), full("s3", job("1", "Senior Backend Engineer")));
        assertEquals(2, ((JobChanged) change.events().getFirst()).version());
    }

    // Cases, check by check (domain doc). Checks are 10 minutes apart; minute 0 is the last check that listed the job.

    @Test
    void a_job_missing_from_complete_checks_closes_an_hour_after_it_first_went_missing() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"), job("2", "Data Engineer"))).state();
        for (int minute = 10; minute < 70; minute += 10) {
            Detection detection = Detector.check(state, fullAt("s" + minute, minute, job("2", "Data Engineer")));
            assertEquals(List.of(), detection.events(), "closed too early, at minute " + minute);
            state = detection.state();
        }

        Detection detection = Detector.check(state, fullAt("s70", 70, job("2", "Data Engineer")));

        JobClosed closed = assertInstanceOf(JobClosed.class, detection.events().getFirst());
        assertEquals(1, detection.events().size());
        assertEquals("greenhouse:riskified:1", closed.jobId());
        assertEquals("riskified", closed.companyId());
        assertEquals("s70", closed.snapshotId());
        assertEquals(2, closed.version());
        assertEquals(CloseReason.VANISHED, closed.reason());
        assertEquals(minute(0), closed.lastSeenAt());
        assertEquals(minute(10), closed.firstMissingAt());
        assertEquals(minute(70), closed.detectedAt());
        assertEquals(KnownJob.Status.CLOSED, detection.state().jobs().get("greenhouse:riskified:1").status());
        assertEquals(List.of(), Detector.check(detection.state(), fullAt("s80", 80, job("2", "Data Engineer"))).events());
    }

    @Test
    void one_complete_check_without_the_job_never_closes_it_however_late() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(state, fullAt("s1", 300));

        assertEquals(List.of(), detection.events());
        assertEquals(minute(300), detection.state().jobs().get("greenhouse:riskified:1").firstMissingAt());
    }

    @Test
    void a_job_listed_again_before_the_hour_starts_its_clock_over() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();
        state = Detector.check(state, fullAt("s20", 20, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s30", 30)).state();

        assertEquals(List.of(), Detector.check(state, fullAt("s70", 70)).events());
        JobClosed closed = (JobClosed) Detector.check(state, fullAt("s90", 90)).events().getFirst();
        assertEquals(minute(20), closed.lastSeenAt());
        assertEquals(minute(30), closed.firstMissingAt());
    }

    @Test
    void incomplete_checks_without_the_job_neither_close_it_nor_count() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, incompleteAt("s10", 10)).state();
        state = Detector.check(state, incompleteAt("s80", 80)).state();

        Detection complete = Detector.check(state, fullAt("s90", 90));

        assertEquals(List.of(), complete.events());
        assertEquals(minute(90), complete.state().jobs().get("greenhouse:riskified:1").firstMissingAt());
    }

    @Test
    void an_incomplete_check_that_lists_the_job_sees_it() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();
        state = Detector.check(state, incompleteAt("s20", 20, job("1", "Backend Engineer"))).state();

        assertEquals(List.of(), Detector.check(state, fullAt("s70", 70)).events());
        assertEquals(minute(20), state.jobs().get("greenhouse:riskified:1").lastSeenAt());
    }

    @Test
    void a_board_down_with_a_job_gone_when_it_returns_is_unreachable_recovers_and_closes_the_job_between() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, failedAt("f10", 10)).state();
        state = Detector.check(state, failedAt("f20", 20)).state();
        Detection third = Detector.check(state, failedAt("f30", 30));
        assertEquals(List.of(), third.events());
        BoardEvent.Unreachable unreachable = assertInstanceOf(BoardEvent.Unreachable.class, third.boardEvents().getFirst());
        assertEquals(minute(30), unreachable.at());
        assertEquals(minute(10), unreachable.since());
        state = Detector.check(third.state(), failedAt("f40", 40)).state();

        Detection back = Detector.check(state, fullAt("s50", 50));
        assertEquals(List.of(), back.events());
        BoardEvent.Recovered recovered = assertInstanceOf(BoardEvent.Recovered.class, back.boardEvents().getFirst());
        assertEquals(minute(50), recovered.at());

        JobClosed closed = (JobClosed) Detector.check(back.state(), fullAt("s110", 110)).events().getFirst();
        assertEquals(minute(0), closed.lastSeenAt());
        assertEquals(minute(50), closed.firstMissingAt());
    }

    @Test
    void a_failed_check_counts_for_nothing() {
        BoardState before = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();

        Detection failed = Detector.check(before, failedAt("f10", 10));
        Detection next = Detector.check(failed.state(), fullAt("s20", 20, job("1", "Backend Engineer")));

        assertEquals(List.of(), failed.events());
        assertEquals(List.of(), failed.boardEvents());
        assertEquals(before.jobs(), failed.state().jobs());
        assertEquals(new BoardStatus(BOARD, minute(0), null), failed.status());
        assertEquals(List.of(), next.events());
        assertEquals(List.of(), next.boardEvents());
        assertEquals(0, next.state().failedChecks());
    }

    @Test
    void two_failures_and_a_good_check_start_the_count_again() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0)).state();
        state = Detector.check(state, failedAt("f10", 10)).state();
        state = Detector.check(state, failedAt("f20", 20)).state();
        state = Detector.check(state, incompleteAt("s30", 30)).state();
        state = Detector.check(state, failedAt("f40", 40)).state();

        Detection detection = Detector.check(state, failedAt("f50", 50));

        assertEquals(List.of(), detection.boardEvents());
        assertEquals(minute(40), detection.state().failingSince());
    }

    @Test
    void an_unreachable_board_is_unreachable_once_and_its_status_says_since_when() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0)).state();
        state = Detector.check(state, failedAt("f10", 10)).state();
        state = Detector.check(state, failedAt("f20", 20)).state();
        Detection third = Detector.check(state, failedAt("f30", 30));

        Detection fourth = Detector.check(third.state(), failedAt("f40", 40));

        assertEquals(new BoardStatus(BOARD, minute(0), minute(10)), third.status());
        assertEquals(third.boardEvents(), Detector.check(state, failedAt("f30", 30)).boardEvents());
        assertEquals(List.of(), fourth.boardEvents());
        assertEquals(new BoardStatus(BOARD, minute(0), minute(10)), fourth.status());
    }

    @Test
    void any_answer_recovers_an_unreachable_board() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0)).state();
        for (int minute = 10; minute <= 30; minute += 10) {
            state = Detector.check(state, failedAt("f" + minute, minute)).state();
        }

        for (BoardSnapshot answer : List.of(incompleteAt("s40", 40), unchangedAt("s40", 40, "s0"), unchangedAt("s40", 40, "other"))) {
            Detection detection = Detector.check(state, answer);

            assertInstanceOf(BoardEvent.Recovered.class, detection.boardEvents().getFirst(), answer.toString());
            assertEquals(new BoardStatus(BOARD, minute(40), null), detection.status());
        }
    }

    @Test
    void a_board_that_fails_from_its_first_check_has_no_good_check_and_discovers_once_it_answers() {
        BoardState state = Detector.firstCheck(failedAt("f0", 0)).state();
        state = Detector.check(state, failedAt("f10", 10)).state();
        Detection third = Detector.check(state, failedAt("f20", 20));
        assertEquals(new BoardStatus(BOARD, null, minute(0)), third.status());

        Detection answered = Detector.check(third.state(), fullAt("s30", 30, job("1", "Backend Engineer")));

        assertInstanceOf(BoardEvent.Recovered.class, answered.boardEvents().getFirst());
        assertInstanceOf(JobDiscovered.class, answered.events().getFirst());
    }

    @Test
    void after_a_gap_of_over_a_day_a_new_job_with_a_site_date_is_posted_and_one_without_is_discovered() {
        // Tacho was off: no check at all for 25 hours.
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();

        Detection detection = Detector.check(state, fullAt("s1500", 25 * 60,
                job("1", "Backend Engineer"), job("2", "Data Engineer"), withoutSiteDate(job("3", "QA Engineer"))));

        assertInstanceOf(JobPosted.class, detection.events().get(0));
        assertInstanceOf(JobDiscovered.class, detection.events().get(1));
        assertEquals(List.of("greenhouse:riskified:2", "greenhouse:riskified:3"), jobIds(detection.events()));
    }

    @Test
    void failed_checks_make_a_gap_too_and_a_day_or_less_is_not_one() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0)).state();
        BoardState down = Detector.check(state, failedAt("f10", 10)).state();
        down = Detector.check(down, failedAt("f1440", 24 * 60)).state();

        assertInstanceOf(JobDiscovered.class, Detector.check(down, fullAt("s1450", 24 * 60 + 10,
                withoutSiteDate(job("1", "Backend Engineer")))).events().getFirst());
        assertInstanceOf(JobPosted.class, Detector.check(state, fullAt("s1440", 24 * 60,
                withoutSiteDate(job("1", "Backend Engineer")))).events().getFirst());
    }

    @Test
    void an_incomplete_answer_after_a_gap_does_not_end_it() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0)).state();
        state = Detector.check(state, incompleteAt("s1500", 25 * 60)).state();

        Detection detection = Detector.check(state, fullAt("s1510", 25 * 60 + 10, withoutSiteDate(job("1", "Backend Engineer"))));

        assertInstanceOf(JobDiscovered.class, detection.events().getFirst());
    }

    @Test
    void after_a_gap_a_job_gone_closes_between_the_last_check_before_and_the_first_complete_one_after() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"), job("2", "Data Engineer"))).state();
        state = Detector.check(state, fullAt("s1500", 25 * 60, job("2", "Data Engineer"))).state();

        JobClosed closed = (JobClosed) Detector.check(state, fullAt("s1560", 26 * 60, job("2", "Data Engineer"))).events().getFirst();

        assertEquals("greenhouse:riskified:1", closed.jobId());
        assertEquals(minute(0), closed.lastSeenAt());
        assertEquals(minute(25 * 60), closed.firstMissingAt());
    }

    @Test
    void unchanged_markers_repeat_the_last_complete_check_and_close_on_time() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"), job("2", "Data Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10, job("2", "Data Engineer"))).state();
        state = Detector.check(state, unchangedAt("s20", 20, "s10")).state();
        assertEquals(minute(20), state.jobs().get("greenhouse:riskified:2").lastSeenAt());

        Detection detection = Detector.check(state, unchangedAt("s70", 70, "s10"));

        JobClosed closed = assertInstanceOf(JobClosed.class, detection.events().getFirst());
        assertEquals("greenhouse:riskified:1", closed.jobId());
        assertEquals("s70", closed.snapshotId());
        assertEquals("riskified", closed.companyId());
        assertEquals(minute(10), closed.firstMissingAt());
    }

    @Test
    void an_unchanged_marker_for_another_snapshot_gives_no_job_events_and_only_counts_as_a_good_check() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();

        Detection detection = Detector.check(state, unchangedAt("s70", 70, "s0"));

        assertEquals(List.of(), detection.events());
        assertEquals(state.withHealth(minute(70), minute(10), 0, null), detection.state());
    }

    @Test
    void a_closed_job_listed_again_is_reopened_with_all_its_facts() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();
        state = Detector.check(state, fullAt("s70", 70)).state();

        Detection detection = Detector.check(state, incompleteAt("s80", 80, job("1", "Senior Backend Engineer")));

        JobReopened reopened = assertInstanceOf(JobReopened.class, detection.events().getFirst());
        assertEquals(1, detection.events().size());
        assertEquals(3, reopened.version());
        assertEquals("s80", reopened.snapshotId());
        assertEquals(minute(80), reopened.detectedAt());
        assertEquals("2026-12-29", reopened.sourceDate());
        assertEquals(job("1", "Senior Backend Engineer").facts(), reopened.facts());
        assertEquals(KnownJob.seen(3, job("1", "Senior Backend Engineer").facts(), minute(80)),
                detection.state().jobs().get("greenhouse:riskified:1"));
        assertEquals(reopened.eventId(),
                Detector.check(state, incompleteAt("s80", 80, job("1", "Senior Backend Engineer"))).events().getFirst().eventId());

        BoardState afterReopen = Detector.check(detection.state(), fullAt("s90", 90)).state();
        assertEquals(List.of(), Detector.check(afterReopen, fullAt("s140", 140)).events());
        JobClosed closedAgain = (JobClosed) Detector.check(afterReopen, fullAt("s150", 150)).events().getFirst();
        assertEquals(4, closedAgain.version());
        assertEquals(minute(80), closedAgain.lastSeenAt());
        assertEquals(minute(90), closedAgain.firstMissingAt());
    }

    @Test
    void the_guard_keeps_holding_while_new_jobs_are_posted_and_closes_the_vanished_ones_after_an_hour() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, jobs(1, 50))).state();
        state = Detector.check(state, fullAt("s10", 10, jobs(21, 50))).state();
        for (int minute = 20; minute < 70; minute += 10) {
            Detection detection = Detector.check(state, fullAt("s" + minute, minute, jobs(21, 50 + minute / 10 - 1)));
            assertEquals(List.of(JobPosted.class), detection.events().stream().map(Object::getClass).toList());
            state = detection.state();
            assertEquals(minute(10), state.heldSince());
        }

        Detection detection = Detector.check(state, fullAt("s70", 70, jobs(21, 55)));

        assertEquals(20, detection.events().size());
        detection.events().forEach(event -> assertInstanceOf(JobClosed.class, event));
    }

    @Test
    void replaying_a_close_gives_the_same_event_id() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, job("1", "Backend Engineer"))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();

        assertEquals(Detector.check(state, fullAt("s70", 70)).events(), Detector.check(state, fullAt("s70", 70)).events());
        assertNotEquals(Detector.check(state, fullAt("s70", 70)).events().getFirst().eventId(),
                Detector.check(state, fullAt("s80", 80)).events().getFirst().eventId());
    }

    @Test
    void the_guard_holds_while_the_missing_jobs_keep_changing_and_accepts_once_they_stay_the_same_for_an_hour() {
        // 20 of 50 vanish at once: over 30%, so it looks like a broken feed.
        BoardState state = Detector.firstCheck(fullAt("s0", 0, jobs(1, 50))).state();
        state = Detector.check(state, fullAt("s10", 10, jobs(21, 50))).state();
        assertEquals(minute(10), state.heldSince());
        // One more goes at minute 40, so the list is not stable yet.
        state = Detector.check(state, fullAt("s40", 40, jobs(22, 50))).state();
        assertEquals(minute(40), state.heldSince());

        Detection stillHeld = Detector.check(state, fullAt("s70", 70, jobs(22, 50)));
        assertEquals(List.of(), stillHeld.events());

        Detection accepted = Detector.check(stillHeld.state(), fullAt("s100", 100, jobs(22, 50)));
        assertEquals(21, accepted.events().size());
        accepted.events().forEach(event -> assertInstanceOf(JobClosed.class, event));
        assertEquals(minute(10), ((JobClosed) accepted.events().getFirst()).firstMissingAt());
        assertEquals(null, accepted.state().heldSince());
    }

    @Test
    void the_guard_accepts_an_empty_feed_that_stays_empty_for_an_hour() {
        BoardState state = Detector.firstCheck(fullAt("s0", 0, jobs(1, 10))).state();
        state = Detector.check(state, fullAt("s10", 10)).state();
        state = Detector.check(state, unchangedAt("s20", 20, "s10")).state();
        assertEquals(List.of(), Detector.check(state, unchangedAt("s60", 60, "s10")).events());

        assertEquals(10, Detector.check(state, unchangedAt("s70", 70, "s10")).events().size());
    }

    @Test
    void the_guard_leaves_alone_fewer_than_five_jobs_or_not_more_than_30_percent() {
        BoardState small = Detector.firstCheck(fullAt("s0", 0, jobs(1, 10))).state();
        small = Detector.check(small, fullAt("s10", 10, jobs(5, 10))).state(); // 4 of 10
        assertEquals(null, small.heldSince());
        assertEquals(4, Detector.check(small, fullAt("s70", 70, jobs(5, 10))).events().size());

        BoardState share = Detector.firstCheck(fullAt("s0", 0, jobs(1, 20))).state();
        share = Detector.check(share, fullAt("s10", 10, jobs(7, 20))).state(); // 6 of 20, exactly 30%
        assertEquals(null, share.heldSince());

        BoardState over = Detector.firstCheck(fullAt("s0", 0, jobs(1, 16))).state();
        assertEquals(minute(10), Detector.check(over, fullAt("s10", 10, jobs(6, 16))).state().heldSince()); // 5 of 16
    }

    @Test
    void a_job_known_without_a_last_sighting_is_never_closed_until_seen() {
        // A state written before last sightings were kept.
        var facts = job("1", "Backend Engineer").facts();
        BoardState old = new BoardState(BOARD, true, List.of("greenhouse:riskified:1"),
                Map.of("greenhouse:riskified:1", new KnownJob(1, facts, null, null, null)), "riskified", "s0", null);
        BoardState state = Detector.check(old, fullAt("s10", 10)).state();

        assertEquals(List.of(), Detector.check(state, fullAt("s70", 70)).events());
        assertEquals(KnownJob.Status.OPEN, state.jobs().get("greenhouse:riskified:1").status());
    }

    @Test
    void unchanged_marker_cannot_be_a_first_check() {
        assertThrows(IllegalArgumentException.class,
                () -> Detector.firstCheck(new BoardSnapshot.Unchanged("s1", BOARD, NINE_FORTY, "s0")));
    }

    @Test
    void full_snapshot_without_company_is_rejected() {
        var noCompany = new BoardSnapshot.Full("s1", BOARD, null, NINE_FORTY, true, List.of(job("1", "Backend Engineer")));

        assertThrows(IllegalArgumentException.class, () -> Detector.firstCheck(noCompany));
    }

    @Test
    void snapshot_for_another_board_is_rejected() {
        BoardState previous = Detector.firstCheck(full("s1")).state();
        var otherBoard = new BoardSnapshot.Full("s2", "greenhouse:other", "other", NINE_FORTY, true, List.of());

        assertThrows(IllegalArgumentException.class, () -> Detector.check(previous, otherBoard));
    }

    private static BoardSnapshot.Full fullAt(String snapshotId, int minute, BoardSnapshot.Job... jobs) {
        return new BoardSnapshot.Full(snapshotId, BOARD, "riskified", minute(minute), true, List.of(jobs));
    }

    private static BoardSnapshot.Full incompleteAt(String snapshotId, int minute, BoardSnapshot.Job... jobs) {
        return new BoardSnapshot.Full(snapshotId, BOARD, "riskified", minute(minute), false, List.of(jobs));
    }

    private static BoardSnapshot.Failed failedAt(String snapshotId, int minute) {
        return new BoardSnapshot.Failed(snapshotId, BOARD, minute(minute), "HTTP 503");
    }

    private static BoardSnapshot.Job withoutSiteDate(BoardSnapshot.Job job) {
        return new BoardSnapshot.Job(null, job.facts());
    }

    private static BoardSnapshot.Unchanged unchangedAt(String snapshotId, int minute, String sameAs) {
        return new BoardSnapshot.Unchanged(snapshotId, BOARD, minute(minute), sameAs);
    }

    private static Instant minute(int minute) {
        return NINE_FORTY.plus(Duration.ofMinutes(minute));
    }

    /** Jobs with site ids from {@code first} to {@code last}, both included. */
    private static BoardSnapshot.Job[] jobs(int first, int last) {
        return IntStream.rangeClosed(first, last).mapToObj(id -> job(String.valueOf(id), "Engineer " + id))
                .toArray(BoardSnapshot.Job[]::new);
    }

    private static BoardSnapshot.Full full(String snapshotId, BoardSnapshot.Job... jobs) {
        return new BoardSnapshot.Full(snapshotId, BOARD, "riskified", NINE_FORTY, true, List.of(jobs));
    }

    private static BoardSnapshot.Full incomplete(String snapshotId, BoardSnapshot.Job... jobs) {
        return new BoardSnapshot.Full(snapshotId, BOARD, "riskified", NINE_FORTY, false, List.of(jobs));
    }

    private static BoardSnapshot.Job job(String siteJobId, String title) {
        return job(siteJobId, title, List.of("Lisbon"), "sha256:ab");
    }

    private static BoardSnapshot.Job job(String siteJobId, String title, List<String> locations, String descriptionFingerprint) {
        return new BoardSnapshot.Job("2026-12-29", new JobFacts(siteJobId, title,
                "https://job-boards.greenhouse.io/riskified/jobs/" + siteJobId, locations, WorkMode.HYBRID, descriptionFingerprint));
    }

    private static List<String> jobIds(List<JobEvent> events) {
        return events.stream().map(JobEvent::jobId).toList();
    }
}
