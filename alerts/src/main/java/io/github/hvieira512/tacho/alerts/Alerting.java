package io.github.hvieira512.tacho.alerts;

import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns one event into a held alert, or into nothing, and remembers how far it got: both in one transaction, so a
 * crash can neither lose an event nor hold the same alert twice. Reads {@code read}, which the projector writes;
 * the caller waits until the projector has passed the event (see {@link AlertsConsumer}).
 */
@Service
public class Alerting {

    private static final Logger log = LoggerFactory.getLogger(Alerting.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient db;
    private final Clock clock;

    Alerting(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Transactional
    public void handle(ConsumerRecord<String, String> record) {
        JobEvent event = parse(record);
        if (event != null && AlertRule.isNews(event, this::closedBefore)) {
            hold(event);
        }
        saveOffset(record.topic(), record.partition(), record.offset() + 1);
    }

    private void hold(JobEvent event) {
        AlertRule.Job job = db.sql("select company_id, title, locations, work_mode, status from read.job where job_id = ?")
                .param(event.jobId())
                .query((rs, row) -> new AlertRule.Job(rs.getString("company_id"), rs.getString("title"),
                        List.of((String[]) rs.getArray("locations").getArray()),
                        WorkMode.fromWireName(rs.getString("work_mode")), "open".equals(rs.getString("status"))))
                .optional()
                // The projector has passed this event, so the job must be there.
                .orElseThrow(() -> new IllegalStateException("job " + event.jobId() + " is not in read.job"));
        AlertProfile profile = AlertProfile.load(db);
        AlertRule.reasons(job, profile).ifPresent(reasons -> db.sql("""
                        insert into me.alert_pending (event_id, job_id, company_id, title, reasons, profile_version, created_at)
                        select ?, ?, ?, ?, ?, ?, ?
                        where not exists (select 1 from me.alert_sent where event_id = ?)
                        on conflict (event_id) do nothing""")
                .params(event.eventId(), event.jobId(), job.companyId(), job.title(), reasons.toArray(String[]::new),
                        profile.version(), Timestamp.from(clock.instant()), event.eventId())
                .update());
    }

    /**
     * When the job closed before this reopen. {@code job.reopened} doesn't carry it (the schema design said it would),
     * so it comes from the job's timeline: the event just before a reopen is always its close.
     */
    private Instant closedBefore(JobReopened reopen) {
        return db.sql("select detected_at from read.job_event where job_id = ? and version = ? and type = 'job.closed'")
                .params(reopen.jobId(), reopen.version() - 1)
                .query(OffsetDateTime.class)
                .optional()
                .map(OffsetDateTime::toInstant)
                .orElseThrow(() -> new IllegalStateException("no job.closed at version %d of job %s before its reopen"
                        .formatted(reopen.version() - 1, reopen.jobId())));
    }

    /** Where this consumer got to in each partition it has read before; empty after a reset. */
    Map<Integer, Long> savedOffsets(String topic) {
        return db.sql("select partition, next_offset from me.alert_offset where topic = ?")
                .param(topic)
                .query((rs, row) -> Map.entry(rs.getInt("partition"), rs.getLong("next_offset")))
                .list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    void saveOffset(String topic, int partition, long nextOffset) {
        db.sql("""
                        insert into me.alert_offset (topic, partition, next_offset) values (?, ?, ?)
                        on conflict (topic, partition) do update set next_offset = excluded.next_offset""")
                .params(topic, partition, nextOffset)
                .update();
    }

    /** The next offset the projector will read in this partition: it has applied every event before it. */
    long projectorNextOffset(String topic, int partition) {
        return db.sql("select next_offset from read.consumer_offset where topic = ? and partition = ?")
                .params(topic, partition)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    /** Null for a type this consumer doesn't know: a newer detector's, skipped like the projector skips it. */
    private static JobEvent parse(ConsumerRecord<String, String> record) {
        JsonNode json = JSON.readTree(record.value());
        String type = json.path("type").asString();
        return switch (type) {
            case "job.posted" -> JSON.treeToValue(json, JobPosted.class);
            case "job.discovered" -> JSON.treeToValue(json, JobDiscovered.class);
            case "job.changed" -> JSON.treeToValue(json, JobChanged.class);
            case "job.closed" -> JSON.treeToValue(json, JobClosed.class);
            case "job.reopened" -> JSON.treeToValue(json, JobReopened.class);
            default -> {
                log.warn("Skipping event of unknown type '{}' at {} partition {} offset {}",
                        type, record.topic(), record.partition(), record.offset());
                yield null;
            }
        };
    }
}
