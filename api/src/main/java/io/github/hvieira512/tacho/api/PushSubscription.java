package io.github.hvieira512.tacho.api;

import java.math.BigInteger;
import java.net.URI;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.EllipticCurve;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * A browser's push subscription as {@code openapi.yaml} describes it, checked when Jackson builds it so a bad body
 * is a 400. The alerts program later posts to the endpoint, so only the browsers' own push services are taken:
 * never an address inside the laptop's network.
 */
record PushSubscription(String endpoint, Keys keys) {

    /** Chrome, Firefox, Edge and Safari; a leading dot means any host under that domain. */
    private static final List<String> PUSH_SERVICES =
            List.of("fcm.googleapis.com", ".push.services.mozilla.com", ".notify.windows.com", ".push.apple.com");

    PushSubscription {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(keys, "keys");
        URI uri = URI.create(endpoint);
        if (endpoint.length() > 2048 || !"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getPort() != -1 || uri.getRawUserInfo() != null
                || PUSH_SERVICES.stream().noneMatch(service -> service.startsWith(".")
                        ? uri.getHost().endsWith(service) : uri.getHost().equals(service))) {
            throw new IllegalArgumentException(
                    "endpoint: a browser push service's https address, no port or user info, at most 2048 characters");
        }
    }

    /** base64url without padding, as browsers send them. */
    record Keys(String p256dh, String auth) {

        private static final ECParameterSpec P256 = p256();

        Keys {
            byte[] publicKey = decode("p256dh", p256dh);
            if (publicKey.length != 65 || publicKey[0] != 4 || !onP256(publicKey)) {
                throw new IllegalArgumentException("p256dh: an uncompressed P-256 public key");
            }
            if (decode("auth", auth).length != 16) {
                throw new IllegalArgumentException("auth: 16 bytes");
            }
        }

        /** y² = x³ + ax + b (mod p): a point anywhere else can't encrypt a push, or is an attack on the key exchange. */
        private static boolean onP256(byte[] uncompressed) {
            EllipticCurve curve = P256.getCurve();
            BigInteger p = ((ECFieldFp) curve.getField()).getP();
            BigInteger x = new BigInteger(1, Arrays.copyOfRange(uncompressed, 1, 33));
            BigInteger y = new BigInteger(1, Arrays.copyOfRange(uncompressed, 33, 65));
            return x.compareTo(p) < 0 && y.compareTo(p) < 0
                    && y.pow(2).mod(p).equals(x.pow(3).add(curve.getA().multiply(x)).add(curve.getB()).mod(p));
        }

        private static ECParameterSpec p256() {
            try {
                AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
                parameters.init(new ECGenParameterSpec("secp256r1"));
                return parameters.getParameterSpec(ECParameterSpec.class);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("this JDK has no P-256", e);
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
