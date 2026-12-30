package io.github.hvieira512.tacho.api;

import java.net.URI;
import java.util.Base64;
import java.util.Objects;

/**
 * A browser's push subscription as {@code openapi.yaml} describes it, checked when Jackson builds it so a bad body
 * is a 400. The alerts program later posts to the endpoint, so only an https address is taken.
 */
record PushSubscription(String endpoint, Keys keys) {

    PushSubscription {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(keys, "keys");
        URI uri = URI.create(endpoint);
        if (endpoint.length() > 2048 || !"https".equals(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("endpoint: an https address, at most 2048 characters");
        }
    }

    /** base64url without padding, as browsers send them. */
    record Keys(String p256dh, String auth) {

        Keys {
            byte[] publicKey = decode("p256dh", p256dh);
            if (publicKey.length != 65 || publicKey[0] != 4) {
                throw new IllegalArgumentException("p256dh: an uncompressed P-256 public key");
            }
            if (decode("auth", auth).length != 16) {
                throw new IllegalArgumentException("auth: 16 bytes");
            }
        }

        private static byte[] decode(String name, String value) {
            Objects.requireNonNull(value, name);
            if (value.contains("=")) {
                throw new IllegalArgumentException(name + ": base64url without padding");
            }
            return Base64.getUrlDecoder().decode(value);
        }
    }
}
