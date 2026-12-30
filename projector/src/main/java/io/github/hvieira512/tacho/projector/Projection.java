package io.github.hvieira512.tacho.projector;

import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobFacts;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.persistence.ConsumerOffset;
import io.github.hvieira512.tacho.persistence.ConsumerOffsetRepository;
import io.github.hvieira512.tacho.persistence.JobRowRepository;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Turns events into rows of {@code read.job}, and remembers how far it got. */
@Service
public class Projection {

    private static final Logger log = LoggerFactory.getLogger(Projection.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JobRowRepository jobs;
    private final ConsumerOffsetRepository offsets;

    Projection(JobRowRepository jobs, ConsumerOffsetRepository offsets) {
        this.jobs = jobs;
        this.offsets = offsets;
    }

    /** Where to start reading a partition: just after the last event applied, or the beginning. */
    long nextOffset(TopicPartition partition) {
        return offsets.findById(new ConsumerOffset.Key(partition.topic(), partition.partition()))
                .map(ConsumerOffset::getNextOffset)
                .orElse(0L);
    }

    /**
     * Applies one event and moves the saved position past it, in one transaction: either both happen or
     * neither does, so a crash at any point can't apply an event twice or lose one. A message that isn't JSON or
     * lacks a required field throws: only our detector writes job.events, so that is our bug, not one to skip.
     */
    @Transactional
    public void apply(ConsumerRecord<String, String> record) {
        JsonNode event = JSON.readTree(record.value());
        String type = event.path("type").asString();
        switch (type) {
            case "job.posted" -> {
                JobPosted posted = JSON.treeToValue(event, JobPosted.class);
                project(record, "posted", posted.jobId(), posted.boardId(), posted.companyId(), posted.version(),
                        posted.detectedAt(), posted.sourceDate(), posted.facts());
            }
            case "job.discovered" -> {
                JobDiscovered found = JSON.treeToValue(event, JobDiscovered.class);
                project(record, "discovered", found.jobId(), found.boardId(), found.companyId(), found.version(),
                        found.detectedAt(), found.sourceDate(), found.facts());
            }
            // A newer detector may send types this projector doesn't show yet; they don't change read.job today.
            default -> log.warn("Skipping event of unknown type '{}' at {}", type, where(record));
        }
        offsets.save(new ConsumerOffset(record.topic(), record.partition(), record.offset() + 1));
    }

    private void project(ConsumerRecord<String, String> record, String origin, String jobId, String boardId,
            String companyId, int version, Instant detectedAt, String sourceDate, JobFacts facts) {
        int applied = jobs.findVersion(jobId).orElse(0);
        if (version <= applied) {
            return; // already applied: a resent event changes nothing
        }
        if (version > applied + 1) {
            throw new IllegalStateException(
                    "Version gap for job %s at %s: last applied version %d, this event is version %d. Stopping rather than skip the missing events."
                            .formatted(jobId, where(record), applied, version));
        }
        jobs.upsert(jobId, boardId, companyId, facts.title(), facts.url(), facts.locations().toArray(String[]::new),
                facts.workMode().wireName(), sourceDate, PostedAt.of(sourceDate, detectedAt), detectedAt, origin,
                version);
    }

    private static String where(ConsumerRecord<?, ?> record) {
        return "%s partition %d offset %d".formatted(record.topic(), record.partition(), record.offset());
    }
}
