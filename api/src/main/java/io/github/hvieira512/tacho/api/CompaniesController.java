package io.github.hvieira512.tacho.api;

import io.github.hvieira512.tacho.domain.Matching.Filters;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The watchlist from {@code ref.company}. Muting is saved through the profile, the one place settings live. */
@RestController
class CompaniesController {

    private final JdbcClient db;

    CompaniesController(JdbcClient db) {
        this.db = db;
    }

    record Company(String id, String name, int openCount, int matchingCount, boolean muted) {}

    private record OpenJob(String companyId, Job job) {}

    @GetMapping("/api/companies")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<Company> companies() {
        Profile profile = ProfileController.current(db);
        Filters filters = profile.filters();
        Map<String, List<Job>> openByCompany = db.sql("""
                        select j.company_id, j.job_id, j.title, c.name as company_name, j.url, j.locations, j.work_mode,
                               j.posted_at
                        from read.job j
                        join ref.company c on c.id = j.company_id
                        where j.status = 'open'
                        """)
                .query((rs, row) -> new OpenJob(rs.getString("company_id"), JobsController.job(rs)))
                .list().stream()
                .collect(Collectors.groupingBy(OpenJob::companyId,
                        Collectors.mapping(OpenJob::job, Collectors.toList())));
        return db.sql("select id, name from ref.company order by lower(name), id")
                .query((rs, row) -> {
                    String id = rs.getString("id");
                    List<Job> open = openByCompany.getOrDefault(id, List.of());
                    return new Company(id, rs.getString("name"), open.size(),
                            (int) open.stream().filter(job -> job.matches(filters)).count(),
                            profile.mutedCompanyIds().contains(id));
                })
                .list();
    }
}
