package io.github.hvieira512.tacho.api;

import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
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
    @GetMapping("/api/jobs")
    List<Job> openJobs() {
        return db.sql("""
                        select j.job_id, j.title, c.name as company_name, j.url, j.locations, j.work_mode, j.posted_at
                        from read.job j
                        join ref.company c on c.id = j.company_id
                        where j.status = 'open'
                        order by j.posted_at desc, j.job_id
                        """)
                .query((rs, row) -> new Job(
                        rs.getString("job_id"),
                        rs.getString("title"),
                        rs.getString("company_name"),
                        rs.getString("url"),
                        List.of((String[]) rs.getArray("locations").getArray()),
                        rs.getString("work_mode"),
                        rs.getObject("posted_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
