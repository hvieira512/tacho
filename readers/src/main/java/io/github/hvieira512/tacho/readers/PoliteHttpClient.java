package io.github.hvieira512.tacho.readers;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.BufferedSource;

/**
 * The one place Tacho talks to the internet, so every rule about being a polite and safe guest lives here and no
 * reader can forget one: an honest user agent, robots.txt, one request per host at a time with a gap between them,
 * {@code Retry-After}, https only, and no private or local addresses, re-checked on every redirect.
 */
public final class PoliteHttpClient {

    static final String USER_AGENT = "Tacho/" + projectVersion() + " (+https://github.com/hvieira512/tacho)";

    private static final Duration ROBOTS_KEPT_FOR = Duration.ofHours(24);
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_BODY_BYTES = 20L * 1024 * 1024;
    // The same test OkHttp uses to decide a host is an address literal and skip the Dns hook.
    private static final Pattern IP_LITERAL = Pattern.compile("([0-9a-fA-F]*:[0-9a-fA-F:.]*)|([\\d.]+)");

    /**
     * @param contentType null when the server sent none
     * @param etag null when the server sent none
     */
    public record Response(int code, String contentType, String etag, String body) {}

    private final Clock clock;
    private final Duration minGap;
    private final boolean httpsOnly;
    private final Predicate<InetAddress> addressAllowed;
    private final OkHttpClient http;
    private final Map<String, Host> hosts = new ConcurrentHashMap<>();

    public PoliteHttpClient(Clock clock) {
        this(clock, Duration.ofSeconds(1), true, PoliteHttpClient::isPublic, Dns.SYSTEM);
    }

    /** For tests: a fake server speaks plain http on loopback, which the public constructor refuses. */
    PoliteHttpClient(
            Clock clock, Duration minGap, boolean httpsOnly, Predicate<InetAddress> addressAllowed, Dns dns) {
        this.clock = clock;
        this.minGap = minGap;
        this.httpsOnly = httpsOnly;
        this.addressAllowed = addressAllowed;
        this.http = new OkHttpClient.Builder()
                // OkHttp connects only to what this returns, so the address checked is the address used.
                .dns(host -> allowedAddresses(host, dns))
                // A proxy would resolve the host itself, out of reach of the check.
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Fetches a URL, following redirects itself so each hop is checked again.
     *
     * @param ifNoneMatch the ETag from the last good read, or null; a server that agrees nothing changed answers 304
     * @throws IOException when the fetch is refused (scheme, address, robots.txt, a host asking us to wait) or fails
     */
    public Response get(HttpUrl url, String ifNoneMatch) throws IOException {
        return follow(url, ifNoneMatch, true);
    }

    private Response follow(HttpUrl url, String ifNoneMatch, boolean checkRobots) throws IOException {
        HttpUrl current = url;
        for (int redirects = 0; ; redirects++) {
            refuseUnsafe(current);
            if (checkRobots && !robots(current).allows(pathAndQuery(current))) {
                throw new IOException("robots.txt disallows " + current);
            }
            // The ETag belongs to the URL asked for, not to wherever it redirects.
            Hop hop = send(current, redirects == 0 ? ifNoneMatch : null);
            if (hop.response() != null) {
                return hop.response();
            }
            HttpUrl next = hop.location() == null ? null : current.resolve(hop.location());
            if (next == null) {
                throw new IOException("redirect without a usable Location from " + current);
            }
            if (redirects == MAX_REDIRECTS) {
                throw new IOException("more than " + MAX_REDIRECTS + " redirects from " + url);
            }
            current = next;
        }
    }

    private void refuseUnsafe(HttpUrl url) throws IOException {
        if (httpsOnly && !url.isHttps()) {
            throw new IOException("only https is allowed: " + url);
        }
        // OkHttp skips the Dns hook for address literals, so those are checked here.
        if (IP_LITERAL.matcher(url.host()).matches() && !addressAllowed.test(InetAddress.getByName(url.host()))) {
            throw new IOException("refused private or local address: " + url);
        }
    }

    private List<InetAddress> allowedAddresses(String host, Dns dns) throws UnknownHostException {
        List<InetAddress> allowed = dns.lookup(host).stream().filter(addressAllowed).toList();
        if (allowed.isEmpty()) {
            throw new UnknownHostException("refused: " + host + " resolves only to private or local addresses");
        }
        return allowed;
    }

    /** Fetched outside the host's lock: robots.txt may redirect to another host, whose lock that fetch takes. */
    private RobotsTxt robots(HttpUrl url) throws IOException {
        Host host = host(url);
        synchronized (host) {
            if (host.robots != null && clock.instant().isBefore(host.robotsFetchedAt.plus(ROBOTS_KEPT_FOR))) {
                return host.robots;
            }
        }
        RobotsTxt robots = fetchRobots(url);
        synchronized (host) {
            host.robots = robots;
            host.robotsFetchedAt = clock.instant();
        }
        return robots;
    }

    private RobotsTxt fetchRobots(HttpUrl url) throws IOException {
        HttpUrl robotsUrl = url.resolve("/robots.txt");
        Response response = follow(robotsUrl, null, false);
        if (response.code() >= 200 && response.code() < 300) {
            return RobotsTxt.parse(response.body());
        }
        // RFC 9309: a missing robots.txt allows everything; a server error or "too many requests" means stay away,
        // and isn't kept.
        if (response.code() >= 400 && response.code() < 500 && response.code() != 429) {
            return RobotsTxt.ALLOW_ALL;
        }
        throw new IOException("robots.txt unavailable (HTTP " + response.code() + ") at " + robotsUrl);
    }

    /** One hop: a final response, or the Location of a redirect (null when the redirect has none). */
    private record Hop(Response response, String location) {}

    /**
     * One request per host at a time: the host's lock is held through the wait, the call and reading the body, and
     * the gap counts from the end of the request.
     */
    private Hop send(HttpUrl url, String ifNoneMatch) throws IOException {
        Host host = host(url);
        synchronized (host) {
            Instant now = clock.instant();
            if (now.isBefore(host.retryAfter)) {
                throw new IOException(url.host() + " asked us to wait until " + host.retryAfter);
            }
            Duration gap = Duration.between(now, host.lastRequestAt.plus(minGap));
            if (gap.isPositive()) {
                try {
                    Thread.sleep(gap);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("interrupted waiting to call " + url.host());
                }
            }
            Request.Builder request = new Request.Builder().url(url).header("User-Agent", USER_AGENT);
            if (ifNoneMatch != null) {
                request.header("If-None-Match", ifNoneMatch);
            }
            try (okhttp3.Response response = http.newCall(request.build()).execute()) {
                if (response.code() == 429 || response.code() == 503) {
                    host.retryAfter = retryAfter(response.header("Retry-After"), clock.instant());
                }
                if (response.isRedirect()) {
                    return new Hop(null, response.header("Location"));
                }
                return new Hop(
                        new Response(
                                response.code(),
                                response.header("Content-Type"),
                                response.header("ETag"),
                                read(response.body())),
                        null);
            } finally {
                host.lastRequestAt = clock.instant();
            }
        }
    }

    /** @return when the host lets us back in; now when the header is missing or unreadable */
    static Instant retryAfter(String header, Instant now) {
        if (header == null) {
            return now;
        }
        String value = header.strip();
        if (value.matches("\\d{1,9}")) {
            return now.plusSeconds(Long.parseLong(value));
        }
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException e) {
            return now;
        }
    }

    private static String read(ResponseBody body) throws IOException {
        BufferedSource source = body.source();
        if (body.contentLength() > MAX_BODY_BYTES || source.request(MAX_BODY_BYTES + 1)) {
            throw new IOException("response larger than " + MAX_BODY_BYTES + " bytes");
        }
        MediaType type = body.contentType();
        Charset charset = type == null ? StandardCharsets.UTF_8 : type.charset(StandardCharsets.UTF_8);
        return source.readString(charset);
    }

    // ponytail: never shrinks; bounded by the watchlist's hosts. Evict idle hosts if Tacho ever reads arbitrary URLs.
    private Host host(HttpUrl url) {
        return hosts.computeIfAbsent(url.scheme() + "://" + url.host() + ":" + url.port(), key -> new Host());
    }

    private static String pathAndQuery(HttpUrl url) {
        return url.encodedQuery() == null ? url.encodedPath() : url.encodedPath() + "?" + url.encodedQuery();
    }

    /**
     * False for loopback, private, link-local, carrier-grade NAT, multicast, unspecified, reserved and benchmarking
     * addresses, IPv6 local addresses, and IPv6 prefixes that tunnel to IPv4 (NAT64, 6to4, Teredo).
     */
    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet6Address v6) {
            boolean uniqueLocal = (bytes[0] & 0xfe) == 0xfc; // fc00::/7
            boolean nat64 = startsWith(bytes, 0x00, 0x64, 0xff, 0x9b); // 64:ff9b::/96, refused as its whole /32
            boolean sixToFour = startsWith(bytes, 0x20, 0x02); // 2002::/16
            boolean teredo = startsWith(bytes, 0x20, 0x01, 0x00, 0x00); // 2001::/32
            return !(uniqueLocal || nat64 || sixToFour || teredo || v6.isIPv4CompatibleAddress());
        }
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        boolean thisNetwork = first == 0; // 0.0.0.0/8
        boolean carrierGradeNat = first == 100 && (second & 0xc0) == 64; // 100.64.0.0/10
        boolean protocolAssignments = startsWith(bytes, 192, 0, 0); // 192.0.0.0/24
        boolean benchmarking = first == 198 && (second & 0xfe) == 18; // 198.18.0.0/15
        boolean reserved = (first & 0xf0) == 240; // 240.0.0.0/4, which holds 255.255.255.255 too
        return !(thisNetwork || carrierGradeNat || protocolAssignments || benchmarking || reserved);
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xff) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static String projectVersion() {
        try (InputStream in = PoliteHttpClient.class.getResourceAsStream("/tacho-readers.properties")) {
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final class Host {
        Instant lastRequestAt = Instant.MIN;
        Instant retryAfter = Instant.MIN;
        RobotsTxt robots;
        Instant robotsFetchedAt;
    }
}
