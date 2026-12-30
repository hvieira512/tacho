package io.github.hvieira512.tacho.persistence;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

/** One row of {@code job_event}, in the schema the program picks: one event applied to a job, as its timeline shows it. Never updated. */
@Entity
@Table(name = "job_event")
@IdClass(JobEventRow.Key.class)
public class JobEventRow {

    public record Key(String jobId, int version) {}

    @Id
    private String jobId;
    @Id
    private int version;
    private String type;
    private Instant detectedAt;
    private String summary;

    protected JobEventRow() {
        // for JPA
    }

    public JobEventRow(String jobId, int version, String type, Instant detectedAt, String summary) {
        this.jobId = jobId;
        this.version = version;
        this.type = type;
        this.detectedAt = detectedAt;
        this.summary = summary;
    }

    public String getJobId() { return jobId; }
    public int getVersion() { return version; }
    public String getType() { return type; }
    public Instant getDetectedAt() { return detectedAt; }
    public String getSummary() { return summary; }
}
