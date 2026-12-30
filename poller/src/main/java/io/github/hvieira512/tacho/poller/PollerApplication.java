package io.github.hvieira512.tacho.poller;

import io.github.hvieira512.tacho.readers.FeedReader;
import io.github.hvieira512.tacho.readers.GreenhouseReader;
import io.github.hvieira512.tacho.readers.PoliteHttpClient;
import java.time.Clock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Reads every active board on a timer and reports what it saw to {@code board.snapshots}. */
@SpringBootApplication
@EnableScheduling
public class PollerApplication {

    public static void main(String[] args) {
        SpringApplication.run(PollerApplication.class, args);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PoliteHttpClient politeHttpClient(Clock clock) {
        return new PoliteHttpClient(clock);
    }

    /** Named after the {@code system} column in {@code ref.board}: the poller finds a board's reader by that name. */
    @Bean
    FeedReader greenhouse(PoliteHttpClient http) {
        return new GreenhouseReader(http);
    }
}
