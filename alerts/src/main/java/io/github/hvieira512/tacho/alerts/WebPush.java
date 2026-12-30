package io.github.hvieira512.tacho.alerts;

import com.zerodeplibs.webpush.PushSubscription;
import com.zerodeplibs.webpush.VAPIDKeyPair;
import com.zerodeplibs.webpush.VAPIDKeyPairs;
import com.zerodeplibs.webpush.httpclient.StandardHttpClientRequestPreparer;
import com.zerodeplibs.webpush.key.PrivateKeySources;
import com.zerodeplibs.webpush.key.PublicKeySources;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends one push to one browser by Web Push: the payload encrypted for that browser alone (aes128gcm, RFC 8291),
 * signed for Tacho's VAPID key (RFC 8292). The push service, Google's for Chrome on Android, passes it on.
 */
class WebPush {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    enum Outcome { ACCEPTED, GONE, FAILED }

    /** One row of {@code me.push_subscription}. */
    record Subscription(String endpoint, String p256dh, String auth) {}

    private final VAPIDKeyPair keys;
    private final String subject;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /**
     * @param publicKey base64url of the uncompressed P-256 point, the form a browser's {@code applicationServerKey} takes
     * @param privateKey base64url of the PKCS#8 DER private key
     * @param subject how the push service can reach whoever runs this sender: a mailto: or https: address
     */
    WebPush(String publicKey, String privateKey, String subject) {
        if (publicKey.isBlank() || privateKey.isBlank()) {
            throw new IllegalStateException(
                    "Set VAPID_PUBLIC_KEY and VAPID_PRIVATE_KEY: cd web && npm run vapid-keys >> ../.env");
        }
        this.keys = VAPIDKeyPairs.of(
                PrivateKeySources.ofPKCS8Bytes(Base64.getUrlDecoder().decode(privateKey)),
                PublicKeySources.ofUncompressedBytes(Base64.getUrlDecoder().decode(publicKey)));
        this.subject = subject;
    }

    /** ACCEPTED on a 2xx; GONE on 404 or 410, when the browser has dropped the subscription; FAILED otherwise. */
    Outcome send(Subscription to, Batch.Push push) throws IOException, InterruptedException {
        var keys = new PushSubscription.Keys();
        keys.setP256dh(to.p256dh());
        keys.setAuth(to.auth());
        var subscription = new PushSubscription();
        subscription.setEndpoint(to.endpoint());
        subscription.setKeys(keys);
        HttpRequest request = StandardHttpClientRequestPreparer.getBuilder()
                .pushSubscription(subscription)
                .vapidJWTExpiresAfter(15, TimeUnit.MINUTES)
                .vapidJWTSubject(subject)
                .pushMessage(JSON.writeValueAsString(push))
                // A phone that is off keeps its pushes waiting at the push service for up to a day.
                .ttl(1, TimeUnit.DAYS)
                .urgencyHigh()
                .build(this.keys)
                .toRequestBuilder()
                .timeout(TIMEOUT)
                .build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status >= 200 && status < 300) return Outcome.ACCEPTED;
        if (status == 404 || status == 410) return Outcome.GONE;
        return Outcome.FAILED;
    }
}
