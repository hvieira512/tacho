package io.github.hvieira512.tacho.e2e;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.math.BigInteger;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;

/**
 * Chrome's push service, faked, and the phone that subscribed to it.
 *
 * <p>The API takes only real push services' addresses ({@code https://fcm.googleapis.com/...}, no port), so the
 * subscription names the real host, and this JVM is pointed at the fake instead: a {@link ProxySelector} sends
 * requests for {@code fcm.googleapis.com} through a {@link MockWebServer} acting as an HTTPS proxy, which answers the
 * tunnelled request itself with a certificate for that name that this JVM trusts. No production code knows; both
 * defaults are JVM-wide, so they are set before the alerts program builds its HTTP client and put back after.
 */
final class FakePushService implements AutoCloseable {

    static final String HOST = "fcm.googleapis.com";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final char[] PASSWORD = "e2e-only".toCharArray();

    /** What reached the push service, the CONNECTs that open a tunnel included. */
    final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    /** The phone's side: its key pair and auth secret, so the test can decrypt what the phone would get. */
    private final KeyPair phone = p256();
    private final byte[] auth = new byte[16];
    private final MockWebServer server = new MockWebServer();
    private final ProxySelector previousProxySelector = ProxySelector.getDefault();
    private final SSLContext previousSslContext;
    /** True until a CONNECT arrives: MockWebServer asks before reading a connection's first request. */
    // ponytail: one connection at a time; two opening at once would share this flag. Track per socket if that changes.
    private volatile boolean expectingConnect = true;

    FakePushService() throws Exception {
        new SecureRandom().nextBytes(auth);
        previousSslContext = SSLContext.getDefault();
        KeyStore certificate = selfSignedCertificate();
        var keys = KeyManagerFactory.getInstance("PKIX");
        keys.init(certificate, PASSWORD);
        var serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keys.getKeyManagers(), null, null);
        var trust = TrustManagerFactory.getInstance("PKIX");
        trust.init(certificate);
        var clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, trust.getTrustManagers(), null);

        server.useHttps(serverTls.getSocketFactory());
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                requests.add(request);
                if (request.getMethod().equals("CONNECT")) {
                    expectingConnect = false;
                    return new MockResponse.Builder().inTunnel().build();
                }
                expectingConnect = true;
                return new MockResponse.Builder().code(201).build();
            }

            @Override
            public MockResponse peek() {
                return expectingConnect ? new MockResponse.Builder().inTunnel().build() : super.peek();
            }
        });
        server.start();

        SSLContext.setDefault(clientTls);
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return HOST.equals(uri.getHost()) ? List.of(server.getProxyAddress()) : List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress address, IOException e) {}
        });
    }

    /** The body of {@code POST /api/push-subscription}, as the phone's browser would send it. */
    String subscription(String token) {
        return """
                {"endpoint": "https://%s/fcm/send/%s", "keys": {"p256dh": "%s", "auth": "%s"}}"""
                .formatted(HOST, token, B64.encodeToString(uncompressed((ECPublicKey) phone.getPublic())),
                        B64.encodeToString(auth));
    }

    /** What the phone's browser does with an aes128gcm push (RFC 8291 and RFC 8188), one record. */
    String decrypt(byte[] body) throws Exception {
        ByteBuffer in = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        in.get(salt);
        in.getInt(); // record size
        byte[] senderKey = new byte[in.get()];
        in.get(senderKey);
        byte[] ciphertext = new byte[in.remaining()];
        in.get(ciphertext);

        var sender = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(
                new BigInteger(1, Arrays.copyOfRange(senderKey, 1, 33)),
                new BigInteger(1, Arrays.copyOfRange(senderKey, 33, 65))), ((ECPublicKey) phone.getPublic()).getParams()));
        var agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(phone.getPrivate());
        agreement.doPhase(sender, true);
        byte[] ecdhSecret = agreement.generateSecret();

        byte[] keyInfo = concat("WebPush: info\0".getBytes(UTF_8), uncompressed((ECPublicKey) phone.getPublic()), senderKey);
        byte[] prk = hmac(salt, hmac(hmac(auth, ecdhSecret), concat(keyInfo, new byte[] {1})));
        byte[] cek = Arrays.copyOf(hmac(prk, "Content-Encoding: aes128gcm\0\1".getBytes(UTF_8)), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, "Content-Encoding: nonce\0\1".getBytes(UTF_8)), 12);

        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);
        // The last record ends with the delimiter 2, then any padding zeros.
        int end = padded.length - 1;
        while (padded[end] == 0) end--;
        if (padded[end] != 2) throw new IllegalStateException("no last-record delimiter");
        return new String(padded, 0, end, UTF_8);
    }

    @Override
    public void close() {
        ProxySelector.setDefault(previousProxySelector);
        SSLContext.setDefault(previousSslContext);
        server.close();
    }

    static KeyPair p256() {
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] uncompressed(ECPublicKey key) {
        return ByteBuffer.allocate(65).put((byte) 4)
                .put(fixed32(key.getW().getAffineX())).put(fixed32(key.getW().getAffineY())).array();
    }

    private static byte[] fixed32(BigInteger n) {
        byte[] bytes = n.toByteArray();
        byte[] out = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, out, 32 - length, length);
        return out;
    }

    /** The JDK has no API to make a certificate; its keytool does, so no extra library for one test certificate. */
    private static KeyStore selfSignedCertificate() throws Exception {
        Path file = Files.createTempDirectory("push-tls").resolve("push.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "push", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "1",
                "-dname", "CN=" + HOST, "-ext", "san=dns:" + HOST, "-storetype", "PKCS12",
                "-keystore", file.toString(), "-storepass", new String(PASSWORD))
                .redirectErrorStream(true).start();
        String output = new String(keytool.getInputStream().readAllBytes(), UTF_8);
        if (keytool.waitFor() != 0) throw new IllegalStateException("keytool failed: " + output);
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(file)) {
            store.load(in, PASSWORD);
        }
        Files.delete(file);
        Files.delete(file.getParent());
        return store;
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        var out = ByteBuffer.allocate(Arrays.stream(parts).mapToInt(p -> p.length).sum());
        for (byte[] part : parts) out.put(part);
        return out.array();
    }
}
