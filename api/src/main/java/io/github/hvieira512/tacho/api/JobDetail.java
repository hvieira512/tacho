package io.github.hvieira512.tacho.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.time.Instant;
import java.util.List;

/**
 * One job with its status and history, as {@code openapi.yaml}'s JobDetail describes it: the job's fields sit at
 * the top level beside the others.
 *
 * @param closedAt null while the job is open, and written out as null: the contract requires the field
 */
record JobDetail(@JsonUnwrapped Job job, String status, Instant closedAt, List<TimelineEntry> timeline) {

    /** One event in the job's history, oldest first. */
    record TimelineEntry(String type, Instant at, int version, String summary) {}
}
