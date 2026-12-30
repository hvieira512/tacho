package io.github.hvieira512.tacho.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.github.hvieira512.tacho.domain.Matching.Filters;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** What happened to matching jobs since the last visit, read from {@code read.job_event}. */
@RestController
class TodayController {

    private static final int MAX_ENTRIES = 100;

    private final JdbcClient db;

    TodayController(JdbcClient db) {
        this.db = db;
    }

    /**
     * @param since null before the first visit
     * @param until the newest event when this was read, matching or not; the cursor the client sends back
     */
    record Today(Instant since, Instant until, List<Entry> entries) {}

    record Entry(@JsonUnwrapped Job job, String type, Instant at, String summary) {}

    record Seen(Instant until) {
        Seen {
            Objects.requireNonNull(until, "until");
        }
    }

    /**
     * One snapshot for the cursor and the events, so {@code until} is exactly the newest event this list could
     * have shown. A job is matched on its facts now, as the job list does, so a job that stopped matching leaves
     * Today too.
     */
    // ponytail: every event since the last visit is read and matched in Java, then cut to the newest 100; fine
    // for a few days away. Older ones past the cut are marked seen with the rest; add paging if that bites.
    @GetMapping("/api/today")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Today today() {
        record Cursor(Instant since, Instant newest) {}
        Cursor cursor = db.sql("""
                        select last_visit_at, (select max(detected_at) from read.job_event) as newest from me.profile
                        """)
                .query((rs, row) -> new Cursor(JobsController.instant(rs, "last_visit_at"),
                        JobsController.instant(rs, "newest")))
                .single();
        Instant since = cursor.since();
        Filters filters = ProfileController.current(db).filters();
        List<Entry> entries = db.sql("""
                        select j.job_id, j.title, c.name as company_name, j.url, j.locations, j.work_mode, j.posted_at,
                               e.type, e.detected_at, e.summary
                        from read.job_event e
                        join read.job j on j.job_id = e.job_id
                        join ref.company c on c.id = j.company_id
                        where e.type in ('job.posted', 'job.changed', 'job.closed', 'job.reopened')
                          and e.detected_at > coalesce(?::timestamptz, '-infinity')
                        order by e.detected_at desc, e.job_id, e.version desc
                        """)
                .param(since == null ? null : since.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> new Entry(JobsController.job(rs), rs.getString("type"),
                        JobsController.instant(rs, "detected_at"), rs.getString("summary")))
                .list().stream()
                .filter(entry -> entry.job().matches(filters))
                .limit(MAX_ENTRIES)
                .toList();
        return new Today(since, cursor.newest() == null ? since : cursor.newest(), entries);
    }

    /**
     * Moves the last visit to the {@code until} the client showed, not to now: an event the projector writes
     * between the GET and this call is newer than that cursor, so it shows next time. Never moves back (another
     * tab may have seen more), and never past the newest event Tacho has, so a wrong clock can't hide the future.
     */
    // ponytail: the cursor is detection time, not commit order. An event detected before {@code until} but written
    // by the projector after the GET (one partition lagging another) is skipped. Rare with one projector a few
    // seconds behind; a commit-ordered sequence on read.job_event fixes it if it ever shows.
    @PostMapping("/api/today/seen")
    ResponseEntity<Void> seen(@RequestBody Seen seen) {
        OffsetDateTime until = seen.until().atOffset(ZoneOffset.UTC);
        db.sql("""
                        update me.profile
                        set last_visit_at = least(?::timestamptz, e.newest)
                        from (select max(detected_at) as newest from read.job_event) e
                        where e.newest is not null
                          and (last_visit_at is null or last_visit_at < least(?::timestamptz, e.newest))
                        """)
                .params(until, until)
                .update();
        return ResponseEntity.noContent().build();
    }
}
