package io.github.hvieira512.tacho.events;

/** Something that happened to one job, as written to {@code job.events}, keyed by {@link #jobId()}. */
public sealed interface JobEvent permits JobPosted, JobDiscovered, JobChanged, JobClosed, JobReopened {

    String eventId();

    String jobId();
}
