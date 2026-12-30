package io.github.hvieira512.tacho.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.hvieira512.tacho.domain.Detector.Detection;
import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.BoardState;
import io.github.hvieira512.tacho.events.BoardState.KnownJob;
import io.github.hvieira512.tacho.events.FactSource;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.WorkMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
        assertEquals(new KnownJob(1, job("2", "Data Engineer").facts()), detection.state().jobs().get("greenhouse:riskified:2"));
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
        assertEquals(new KnownJob(2, job("1", "Senior Backend Engineer").facts()),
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
        assertEquals(previous, detection.state());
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
        assertEquals(new KnownJob(1, job("1", "Backend Engineer").facts()), baseline.state().jobs().get("greenhouse:riskified:1"));

        Detection change = Detector.check(baseline.state(), full("s3", job("1", "Senior Backend Engineer")));
        assertEquals(2, ((JobChanged) change.events().getFirst()).version());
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
