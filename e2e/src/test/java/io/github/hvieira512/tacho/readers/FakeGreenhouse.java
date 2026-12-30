package io.github.hvieira512.tacho.readers;

import java.time.Clock;
import java.time.Duration;
import okhttp3.Dns;
import okhttp3.HttpUrl;

/**
 * Lives in the readers' package to reach their test constructors: a fake server speaks plain http on loopback,
 * which the production client refuses. Production checks stay untouched.
 */
public final class FakeGreenhouse {

    private FakeGreenhouse() {}

    public static FeedReader reader(HttpUrl server) {
        PoliteHttpClient http = new PoliteHttpClient(
                Clock.systemUTC(), Duration.ZERO, false, a -> a.isLoopbackAddress(), Dns.SYSTEM);
        return new GreenhouseReader(http, server);
    }
}
