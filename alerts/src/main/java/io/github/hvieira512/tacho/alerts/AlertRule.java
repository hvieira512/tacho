package io.github.hvieira512.tacho.alerts;

import io.github.hvieira512.tacho.domain.Matching;
import io.github.hvieira512.tacho.events.JobChanged;
import io.github.hvieira512.tacho.events.JobClosed;
import io.github.hvieira512.tacho.events.JobDiscovered;
import io.github.hvieira512.tacho.events.JobEvent;
import io.github.hvieira512.tacho.events.JobPosted;
import io.github.hvieira512.tacho.events.JobReopened;
import io.github.hvieira512.tacho.events.WorkMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** What reaches the phone: which events are news, and which jobs are worth a push. Pure. */
final class AlertRule {

    /** A job back within this long of its close most likely flickered on the board; it never alerts. */
    static final Duration REOPEN_SILENCE = Duration.ofHours(24);

    private AlertRule() {}

    /**
     * A job's current facts, as {@code read.job} has them.
     *
     * @param open false when the projector has already applied a later close: the job is gone, so not worth a push
     */
    record Job(String companyId, String title, List<String> locations, WorkMode workMode, boolean open) {}

    /**
     * Whether the event is news for Hugo, whoever the job is. Discovered jobs were there before Tacho looked; a
     * closed job is never news; a change only to the description isn't either.
     *
     * @param closedAt when a reopened job closed; asked only for a reopen
     */
    static boolean isNews(JobEvent event, Function<JobReopened, Instant> closedAt) {
        return switch (event) {
            case JobPosted e -> true;
            case JobChanged e -> !e.changes().keySet().equals(Set.of("descriptionFingerprint"));
            case JobReopened e -> !e.detectedAt().isBefore(closedAt.apply(e).plus(REOPEN_SILENCE));
            case JobDiscovered e -> false;
            case JobClosed e -> false;
        };
    }

    /** Why the job is worth a push, or empty when it isn't: it closed since, doesn't match, or its company is muted. */
    static Optional<List<String>> reasons(Job job, AlertProfile profile) {
        if (!job.open() || profile.mutedCompanyIds().contains(job.companyId())) {
            return Optional.empty();
        }
        Matching.Match match = Matching.match(job.title(), job.locations(), job.workMode(), profile.filters());
        return match.matches() ? Optional.of(match.reasons()) : Optional.empty();
    }
}
