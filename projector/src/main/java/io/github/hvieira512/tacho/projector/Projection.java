package io.github.hvieira512.tacho.projector;

import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import io.github.hvieira512.tacho.persistence.ConsumerOffset;
import io.github.hvieira512.tacho.persistence.ConsumerOffsetRepository;
import io.github.hvieira512.tacho.persistence.JobEventRow;
import io.github.hvieira512.tacho.persistence.JobRow;
import io.github.hvieira512.tacho.persistence.JobRowRepository;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns events into two read models from the one stream: the current picture of each job in {@code read.job}, and
 * its history in {@code read.job_event}. Remembers how far it got.
 */
@Service
public class Projection {

    private static final Logger log = LoggerFactory.getLogger(Projection.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JobRowRepository jobs;
    private final EntityManager entityManager;
    private final ConsumerOffsetRepository offsets;

    Projection(JobRowRepository jobs, EntityManager entityManager, ConsumerOffsetRepository offsets) {
        this.jobs = jobs;
        this.entityManager = entityManager;
        this.offsets = offsets;
    }

    /** Where to start reading a partition: just after the last event applied, or the beginning. */
    long nextOffset(TopicPartition partition) {
        return offsets.findById(new ConsumerOffset.Key(partition.topic(), partition.partition()))
                .map(ConsumerOffset::getNextOffset)
                .orElse(0L);
    }

    /**
     * Applies one event, records it in the job's timeline and moves the saved position past it, in one
     * transaction: either all happen or none does, so a crash at any point can't apply an event twice or lose one.
     * A message that isn't JSON or lacks a required field throws: only our detector writes job.events, so that is
     * our bug, not one to skip.
     */
    @Transactional
    public void apply(ConsumerRecord<String, String> record) {
        JsonNode json = JSON.readTree(record.value());
        String type = json.path("type").asString();
        JobEvent event = switch (type) {
            case "job.posted" -> JSON.treeToValue(json, JobPosted.class);
            case "job.discovered" -> JSON.treeToValue(json, JobDiscovered.class);
            case "job.changed" -> JSON.treeToValue(json, JobChanged.class);
            case "job.closed" -> JSON.treeToValue(json, JobClosed.class);
            case "job.reopened" -> JSON.treeToValue(json, JobReopened.class);
            default -> null;
        };
        if (event == null) {
            // A newer detector may send types this projector doesn't know yet; skip them rather than stop.
            log.warn("Skipping event of unknown type '{}' at {}", type, where(record));
        } else {
            TimelineEntry entry = TimelineEntry.of(event);
            if (isNext(record, event.jobId(), entry.version())) {
                project(event);
                // persist, not save: a plain insert, so a second row for the same version fails instead of updating.
                entityManager.persist(new JobEventRow(event.jobId(), entry.version(), type, entry.detectedAt(), entry.summary()));
            }
        }
        offsets.save(new ConsumerOffset(record.topic(), record.partition(), record.offset() + 1));
    }

    /** False for an event already applied; throws on a gap rather than skip the events in between. */
    private boolean isNext(ConsumerRecord<?, ?> record, String jobId, int version) {
        int applied = jobs.findVersion(jobId).orElse(0);
        if (version <= applied) {
            return false; // already applied: a resent event changes nothing
        }
        if (version > applied + 1) {
            throw new IllegalStateException(
                    "Version gap for job %s at %s: last applied version %d, this event is version %d. Stopping rather than skip the missing events."
                            .formatted(jobId, where(record), applied, version));
        }
        return true;
    }

    private void project(JobEvent event) {
        switch (event) {
            case JobPosted e -> upsert(e.jobId(), e.boardId(), e.companyId(), e.version(), e.sourceDate(),
                    PostedAt.of(e.sourceDate(), e.detectedAt()), e.detectedAt(), "posted", e.facts());
            case JobDiscovered e -> upsert(e.jobId(), e.boardId(), e.companyId(), e.version(), e.sourceDate(),
                    PostedAt.of(e.sourceDate(), e.detectedAt()), e.detectedAt(), "discovered", e.facts());
            case JobChanged e -> {
                JobRow row = jobs.findById(e.jobId()).orElseThrow();
                if ("closed".equals(row.getStatus())) {
                    // Only open jobs change; the upsert below would quietly reopen this one.
                    throw new IllegalStateException("job.changed for closed job %s at version %d"
                            .formatted(e.jobId(), e.version()));
                }
                // Facts read.job doesn't keep (the description's fingerprint, the site's own id) only reach the timeline.
                var changes = e.changes();
                String title = changes.containsKey("title") ? (String) changes.get("title").after() : row.getTitle();
                String url = changes.containsKey("url") ? (String) changes.get("url").after() : row.getUrl();
                List<?> locations = changes.containsKey("locations")
                        ? (List<?>) changes.get("locations").after() : row.getLocations();
                String workMode = changes.containsKey("workMode")
                        ? WorkMode.fromWireName((String) changes.get("workMode").after()).wireName() : row.getWorkMode();
                jobs.upsert(e.jobId(), e.boardId(), e.companyId(), title, url, locations.toArray(String[]::new),
                        workMode, row.getSourceDate(), row.getPostedAt(), row.getFirstSeenAt(), row.getOrigin(),
                        e.version());
            }
            // When Tacho decided it was gone. It really closed sometime between lastSeenAt and firstMissingAt;
            // the timeline shows the moment Tacho knew, like every other entry.
            case JobClosed e -> jobs.close(e.jobId(), e.detectedAt(), e.version());
            case JobReopened e -> {
                JobRow row = jobs.findById(e.jobId()).orElseThrow();
                // Without a site date, the job keeps the dates it had, so reopening never makes it look new.
                boolean hasDate = e.sourceDate() != null;
                upsert(e.jobId(), e.boardId(), e.companyId(), e.version(),
                        hasDate ? e.sourceDate() : row.getSourceDate(),
                        hasDate ? PostedAt.of(e.sourceDate(), row.getFirstSeenAt()) : row.getPostedAt(),
                        row.getFirstSeenAt(), row.getOrigin(), e.facts());
            }
        }
    }

    private void upsert(String jobId, String boardId, String companyId, int version, String sourceDate,
            Instant postedAt, Instant firstSeenAt, String origin, JobFacts facts) {
        jobs.upsert(jobId, boardId, companyId, facts.title(), facts.url(), facts.locations().toArray(String[]::new),
                facts.workMode().wireName(), sourceDate, postedAt, firstSeenAt, origin, version);
    }

    private static String where(ConsumerRecord<?, ?> record) {
        return "%s partition %d offset %d".formatted(record.topic(), record.partition(), record.offset());
    }
}
