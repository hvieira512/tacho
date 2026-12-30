package io.github.hvieira512.tacho.alerts;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;

/** When held alerts go out, and the one push they become. Pure. */
final class Batch {

    static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

    private Batch() {}

    /** One row of {@code me.alert_pending}. */
    record Pending(String eventId, String jobId, String companyId, String title, Instant createdAt) {}

    /** What the service worker shows: {@code {title, body, url}}, url being where a tap opens Tacho. */
    record Push(String title, String body, String url) {}

    /** Inside the quiet hours, Europe/Lisbon wall-clock time. Equal start and end mean no quiet hours. */
    static boolean quiet(Instant now, LocalTime start, LocalTime end) {
        LocalTime time = now.atZone(LISBON).toLocalTime();
        if (start.isBefore(end)) {
            return !time.isBefore(start) && time.isBefore(end);
        }
        // Over midnight, e.g. 23:00 to 08:00; or empty when start equals end.
        return !start.equals(end) && (!time.isBefore(start) || time.isBefore(end));
    }

    /**
     * Whether the held alerts go out now: outside quiet hours, once the oldest has waited a merge window. The first
     * alert opens the window and every alert that arrives before it ends rides in the same push; alerts held
     * through the quiet hours all go out together when they end.
     */
    static boolean due(List<Pending> pending, Instant now, AlertProfile profile) {
        if (pending.isEmpty() || quiet(now, profile.quietStart(), profile.quietEnd())) {
            return false;
        }
        Instant oldest = pending.stream().map(Pending::createdAt).min(Comparator.naturalOrder()).orElseThrow();
        return !now.isBefore(oldest.plus(profile.mergeWindow()));
    }

    /**
     * One push for all of them: a single job opens its page; several are counted, by job, with the newest one's title,
     * and open Tacho's front page. "Newest" is the one handled last, which is close to, but not exactly, the order
     * the jobs were detected in across partitions.
     */
    static Push push(List<Pending> pending) {
        Pending newest = pending.stream()
                .max(Comparator.comparing(Pending::createdAt).thenComparing(Pending::eventId))
                .orElseThrow();
        long jobs = pending.stream().map(Pending::jobId).distinct().count();
        if (jobs == 1) {
            return new Push("New matching job", newest.title(), "/#/jobs/" + encode(newest.jobId()));
        }
        return new Push(jobs + " new matching jobs", "Newest: " + newest.title(), "/");
    }

    /** As the web app's encodeURIComponent does for a job id: ':' becomes %3A. */
    private static String encode(String jobId) {
        return URLEncoder.encode(jobId, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
