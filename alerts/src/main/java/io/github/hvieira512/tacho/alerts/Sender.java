package io.github.hvieira512.tacho.alerts;

import java.io.IOException;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the held alerts once they are due, merged into one push per phone.
 *
 * <p>The order is what keeps a restart from pushing twice. First, in one transaction, the due alerts move from
 * {@code me.alert_pending} to {@code me.alert_sent}, by event id; an event already in {@code alert_sent} isn't
 * pushed again. Only after that commits does the push go out. A crash between the commit and the push loses that
 * one push: the alerts are recorded as sent and nobody is told, though the jobs still show in Tacho. That is the
 * trade: at most once, never twice. Pushing first and recording after would turn the same crash into a second push.
 */
@Component
class Sender {

    private static final Logger log = LoggerFactory.getLogger(Sender.class);
    private static final Duration RETRY_AFTER = Duration.ofSeconds(2);

    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final WebPush webPush;

    Sender(JdbcClient db, TransactionTemplate transaction, Clock clock, WebPush webPush) {
        this.db = db;
        this.transaction = transaction;
        this.clock = clock;
        this.webPush = webPush;
    }

    @Scheduled(fixedDelayString = "${tacho.alerts.send-every:PT30S}")
    void sendDue() throws InterruptedException {
        Optional<Batch.Push> push = transaction.execute(status -> recordDue());
        if (push == null || push.isEmpty()) {
            return;
        }
        List<WebPush.Subscription> subscriptions = db.sql("select endpoint, p256dh, auth from me.push_subscription")
                .query(WebPush.Subscription.class)
                .list();
        if (subscriptions.isEmpty()) {
            log.info("No phone has turned alerts on; recorded without a push: {}", push.get().title());
        }
        for (WebPush.Subscription subscription : subscriptions) {
            send(subscription, push.get());
        }
    }

    /** Moves the due alerts to {@code alert_sent} and returns their push; empty when nothing is due or new. */
    private Optional<Batch.Push> recordDue() {
        Instant now = clock.instant();
        // The consumer may add rows meanwhile; only the ones read here are moved, the others wait for the next round.
        List<Batch.Pending> held = db.sql("select event_id, job_id, company_id, title, created_at from me.alert_pending")
                .query((rs, row) -> new Batch.Pending(rs.getString("event_id"), rs.getString("job_id"),
                        rs.getString("company_id"), rs.getString("title"), rs.getTimestamp("created_at").toInstant()))
                .list();
        AlertProfile profile = AlertProfile.load(db);
        // A company muted while its alert waited never alerts: dropped, not recorded as sent.
        String[] muted = held.stream().filter(p -> profile.mutedCompanyIds().contains(p.companyId()))
                .map(Batch.Pending::eventId).toArray(String[]::new);
        if (muted.length > 0) {
            db.sql("delete from me.alert_pending where event_id = any(?)").param(muted).update();
        }
        List<Batch.Pending> pending = held.stream().filter(p -> !profile.mutedCompanyIds().contains(p.companyId())).toList();
        if (!Batch.due(pending, now, profile)) {
            return Optional.empty();
        }
        String[] eventIds = pending.stream().map(Batch.Pending::eventId).toArray(String[]::new);
        Set<String> recorded = Set.copyOf(db.sql("""
                        insert into me.alert_sent (event_id, job_id, sent_at, reasons, profile_version)
                        select event_id, job_id, ?, reasons, profile_version from me.alert_pending where event_id = any(?)
                        on conflict (event_id) do nothing
                        returning event_id""")
                .params(Timestamp.from(now), eventIds)
                .query(String.class)
                .list());
        db.sql("delete from me.alert_pending where event_id = any(?)").param(eventIds).update();
        List<Batch.Pending> fresh = pending.stream().filter(p -> recorded.contains(p.eventId())).toList();
        return fresh.isEmpty() ? Optional.empty() : Optional.of(Batch.push(fresh));
    }

    /** One phone's trouble never stops the others: every failure is logged, by host only, and the loop goes on. */
    private void send(WebPush.Subscription subscription, Batch.Push push) throws InterruptedException {
        try {
            int status = webPush.send(subscription, push);
            if (status == 429 || status >= 500) {
                // The push service refused it, so it wasn't delivered and one retry can't make a second push.
                Thread.sleep(RETRY_AFTER);
                status = webPush.send(subscription, push);
            }
            if (status >= 200 && status < 300) {
                log.info("Pushed \"{}\" to {}", push.title(), host(subscription));
            } else if (status == 404 || status == 410) {
                // The browser dropped this subscription; the phone turns alerts on again to get a new one.
                db.sql("delete from me.push_subscription where endpoint = ?").param(subscription.endpoint()).update();
                log.warn("Push subscription at {} is gone ({}); deleted it", host(subscription), status);
            } else {
                // 403 is usually a subscription made with other VAPID keys; 429 and 5xx, the push service's trouble.
                log.error("Push to {} answered {}; \"{}\" is lost", host(subscription), status, push.title());
            }
        } catch (IOException | RuntimeException e) {
            // Only the exception's type: its message may hold the endpoint, the browser's secret address.
            log.error("Push to {} failed with {}; \"{}\" is lost", host(subscription), e.getClass().getName(), push.title());
        }
    }

    /** The endpoint's path is the browser's secret address; logs show only the host. */
    private static String host(WebPush.Subscription subscription) {
        return URI.create(subscription.endpoint()).getHost();
    }
}
