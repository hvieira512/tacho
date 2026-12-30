package io.github.hvieira512.tacho.persistence;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.NamedNativeQuery;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One row of {@code job}: the current picture of a job, as the screens read it. */
// No schema here: the program picks one (read, or rebuild while replaying), and {h-schema} in the queries follows it.
@Entity
@Table(name = "job")
// Native SQL because JPQL has no upsert. first_seen_at and origin keep the values from the first event.
// Every event that carries facts (posted, changed, reopened) leaves the job open, so an update also reopens it.
// The where clause is a last line of defence: an older version never overwrites a newer one.
@NamedNativeQuery(name = "JobRow.upsert", query = """
        insert into {h-schema}job (job_id, board_id, company_id, title, url, locations, work_mode,
                              source_date, posted_at, first_seen_at, origin, version)
        values (:jobId, :boardId, :companyId, :title, :url, :locations, :workMode,
                :sourceDate, :postedAt, :firstSeenAt, :origin, :version)
        on conflict (job_id) do update set
            board_id = excluded.board_id, company_id = excluded.company_id, title = excluded.title,
            url = excluded.url, locations = excluded.locations, work_mode = excluded.work_mode,
            source_date = excluded.source_date, posted_at = excluded.posted_at, version = excluded.version,
            status = 'open', closed_at = null
        where {h-schema}job.version < excluded.version
        """)
@NamedNativeQuery(name = "JobRow.close", query = """
        update {h-schema}job set status = 'closed', closed_at = :closedAt, version = :version
        where job_id = :jobId and version < :version
        """)
@NamedNativeQuery(name = "JobRow.findVersion", query = "select version from {h-schema}job where job_id = :jobId")
public class JobRow {

    @Id
    private String jobId;
    private String boardId;
    private String companyId;
    private String title;
    private String url;
    @JdbcTypeCode(SqlTypes.ARRAY)
    private List<String> locations;
    private String workMode;
    private String sourceDate;
    private Instant postedAt;
    private Instant firstSeenAt;
    private String origin;
    private String status;
    private Instant closedAt;
    // The version of the last event applied. Not JPA's @Version: the events number themselves.
    private int version;

    protected JobRow() {
        // for JPA
    }

    public String getJobId() { return jobId; }
    public String getBoardId() { return boardId; }
    public String getCompanyId() { return companyId; }
    public String getTitle() { return title; }
    public String getUrl() { return url; }
    public List<String> getLocations() { return locations; }
    public String getWorkMode() { return workMode; }
    public String getSourceDate() { return sourceDate; }
    public Instant getPostedAt() { return postedAt; }
    public Instant getFirstSeenAt() { return firstSeenAt; }
    public String getOrigin() { return origin; }
    public String getStatus() { return status; }
    public Instant getClosedAt() { return closedAt; }
    public int getVersion() { return version; }
}
