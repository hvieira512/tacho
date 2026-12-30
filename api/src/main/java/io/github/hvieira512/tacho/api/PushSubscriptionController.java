package io.github.hvieira512.tacho.api;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Saves the phone's push subscription in {@code me.push_subscription}, where the alerts program finds it. */
@RestController
class PushSubscriptionController {

    private final JdbcClient db;

    PushSubscriptionController(JdbcClient db) {
        this.db = db;
    }

    /** One row per endpoint: a browser that subscribes again replaces its keys instead of adding a second row. */
    @PostMapping("/api/push-subscription")
    ResponseEntity<Void> save(@RequestBody PushSubscription subscription) {
        db.sql("""
                        insert into me.push_subscription (endpoint, p256dh, auth) values (?, ?, ?)
                        on conflict (endpoint) do update set p256dh = excluded.p256dh, auth = excluded.auth""")
                .params(subscription.endpoint(), subscription.keys().p256dh(), subscription.keys().auth())
                .update();
        return ResponseEntity.noContent().build();
    }
}
