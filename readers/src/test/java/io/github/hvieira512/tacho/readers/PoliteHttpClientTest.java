package io.github.hvieira512.tacho.readers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PoliteHttpClientTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0",
        "224.0.0.1", "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "::ffff:10.0.0.1", "::10.0.0.1",
        "198.18.0.1", "198.19.255.255", "192.0.0.8", "240.0.0.1", "255.255.255.255",
        "64:ff9b::808:808", "2002:808:808::1", "2001:0:4136:e378::1"
    })
    void privateAndLocalAddressesAreNotPublic(String address) throws UnknownHostException {
        assertFalse(PoliteHttpClient.isPublic(InetAddress.getByName(address)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"104.18.0.1", "8.8.8.8", "198.20.0.1", "192.0.2.1", "2606:4700::1111", "2001:4860::8888"})
    void publicAddressesArePublic(String address) throws UnknownHostException {
        assertTrue(PoliteHttpClient.isPublic(InetAddress.getByName(address)));
    }

    @Test
    void theRealClientRefusesPlainHttpAndLocalAddresses() {
        PoliteHttpClient http = new PoliteHttpClient(Clock.systemUTC());

        assertThrows(IOException.class, () -> http.get(HttpUrl.get("http://example.com/"), null));
        assertThrows(IOException.class, () -> http.get(HttpUrl.get("https://127.0.0.1/"), null));
        assertThrows(IOException.class, () -> http.get(HttpUrl.get("https://[::1]/"), null));
        assertThrows(IOException.class, () -> http.get(HttpUrl.get("https://localhost/"), null));
    }

    @Test
    void requestsToOneHostKeepTheMinimumGap() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            for (int i = 0; i < 3; i++) {
                server.enqueue(new MockResponse.Builder().code(404).build()); // robots.txt, then two pages
            }
            server.start();
            PoliteHttpClient http = new PoliteHttpClient(
                    Clock.systemUTC(), Duration.ofMillis(300), false, InetAddress::isLoopbackAddress, Dns.SYSTEM);

            long started = System.nanoTime();
            http.get(server.url("/a"), null);
            http.get(server.url("/b"), null);

            // Three requests, two gaps.
            assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofMillis(600)) >= 0);
        }
    }

    @Test
    void retryAfterReadsSecondsAndDates() {
        Instant now = Instant.parse("2026-12-30T10:00:00Z");

        assertEquals(now.plusSeconds(120), PoliteHttpClient.retryAfter("120", now));
        assertEquals(Instant.parse("2026-12-30T11:00:00Z"), PoliteHttpClient.retryAfter("Wed, 30 Dec 2026 11:00:00 GMT", now));
        assertEquals(now, PoliteHttpClient.retryAfter("soon", now));
    }
}
