package io.github.hvieira512.tacho.api;

import io.github.hvieira512.tacho.domain.Matching;
import io.github.hvieira512.tacho.domain.Matching.Filters;
import io.github.hvieira512.tacho.events.WorkMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class JobsController {

    private final JdbcClient db;

    JobsController(JdbcClient db) {
        this.db = db;
    }

    // ponytail: the inner join deliberately drops a job with no ref.company row; companies are never deleted, so
    // that would be a bug upstream, not something to show. Every open job in one response (about 200 today);
    // add paging when the list outgrows a page.
    // ponytail: matching filters in Java after the query, every job against the profile; fine for a few hundred
    // jobs, and the rule stays in domain instead of being copied into SQL.
    @GetMapping("/api/jobs")
    List<Job> openJobs(@RequestParam(name = "match", defaultValue = "false") boolean match) {
        List<Job> open = db.sql("""
                        select j.job_id, j.title, c.name as company_name, j.url, j.locations, j.work_mode, j.posted_at
                        from read.job j
                        join ref.company c on c.id = j.company_id
                        where j.status = 'open'
                        order by j.posted_at desc, j.job_id
                        """)
                .query((rs, row) -> job(rs))
                .list();
        if (!match) {
            return open;
        }
        Filters filters = ProfileController.current(db).filters();
        return open.stream()
                .filter(job -> Matching.match(job.title(), job.locations(), WorkMode.fromWireName(job.workMode()), filters)
                        .matches())
                .toList();
    }

    /**
     * Any job Tacho has seen, open or closed, with its timeline. The id contains ':'; Spring decodes the path
     * segment, so a client may send it raw or as %3A. One snapshot of the database for both queries, so the
     * timeline can't run ahead of the job's status when the projector commits in between.
     */
    @GetMapping("/api/jobs/{jobId}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    ResponseEntity<JobDetail> oneJob(@PathVariable("jobId") String jobId) {
        var detail = db.sql("""
                        select j.job_id, j.title, c.name as company_name, j.url, j.locations, j.work_mode, j.posted_at,
                               j.status, j.closed_at
                        from read.job j
                        join ref.company c on c.id = j.company_id
                        where j.job_id = ?
                        """)
                .param(jobId)
                .query((rs, row) -> new JobDetail(job(rs), rs.getString("status"), instant(rs, "closed_at"), timeline(jobId)))
                .optional();
        return ResponseEntity.of(detail);
    }

    private List<JobDetail.TimelineEntry> timeline(String jobId) {
        return db.sql("select type, detected_at, version, summary from read.job_event where job_id = ? order by version")
                .param(jobId)
                .query((rs, row) -> new JobDetail.TimelineEntry(rs.getString("type"), instant(rs, "detected_at"),
                        rs.getInt("version"), rs.getString("summary")))
                .list();
    }

    private static Job job(ResultSet rs) throws SQLException {
        return new Job(
                rs.getString("job_id"),
                rs.getString("title"),
                rs.getString("company_name"),
                rs.getString("url"),
                List.of((String[]) rs.getArray("locations").getArray()),
                rs.getString("work_mode"),
                instant(rs, "posted_at"));
    }

    /** Null when the column is. */
    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
