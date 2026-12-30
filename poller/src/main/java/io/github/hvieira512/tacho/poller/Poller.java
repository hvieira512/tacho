package io.github.hvieira512.tacho.poller;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.readers.FeedReader;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Every round, reads each active board once, one at a time, and sends what it saw. It reports; it never decides. */
@Component
class Poller {

    static final String TOPIC = "board.snapshots";

    private static final Logger log = LoggerFactory.getLogger(Poller.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Board(String id, String companyId, String system, String slug) {}

    private final JdbcClient db;
    private final Map<String, FeedReader> readersBySystem;
    private final KafkaTemplate<String, String> kafka;
    private final SnapshotDecider decider;
    private final Duration maxJitter;

    /** @param readersBySystem every {@link FeedReader} bean, by bean name, which is the board's system */
    Poller(
            JdbcClient db,
            Map<String, FeedReader> readersBySystem,
            KafkaTemplate<String, String> kafka,
            Clock clock,
            @Value("${tacho.poller.max-jitter}") Duration maxJitter) {
        this.db = db;
        this.readersBySystem = readersBySystem;
        this.kafka = kafka;
        this.decider = new SnapshotDecider(clock);
        this.maxJitter = maxJitter;
    }

    // A fixed delay counts from the end of the last round, so no board is read more often than the interval.
    // The first round waits an interval too, so a poller restarting in a loop can't read a board more often.
    @Scheduled(initialDelayString = "${tacho.poller.interval}", fixedDelayString = "${tacho.poller.interval}")
    void pollActiveBoards() throws InterruptedException {
        // Jitter, so rounds don't land on the same second every time.
        Thread.sleep(ThreadLocalRandom.current().nextLong(maxJitter.toMillis() + 1));
        for (Board board : activeBoards()) {
            try {
                poll(board);
            } catch (Exception e) {
                // One board's trouble must not stop the others; it is tried again next round.
                log.error("Polling {} failed", board.id(), e);
            }
        }
    }

    private List<Board> activeBoards() {
        return db.sql("select id, company_id, system, slug from ref.board where status = 'active' order by id")
                .query(Board.class)
                .list();
    }

    void poll(Board board) throws Exception {
        FeedReader reader = readersBySystem.get(board.system());
        if (reader == null) {
            throw new IllegalStateException("no reader for system " + board.system());
        }
        FeedReader.Outcome outcome = reader.read(board.slug());
        var snapshot = decider.decide(board, outcome);
        if (snapshot.isEmpty() && outcome instanceof FeedReader.Outcome.Unchanged) {
            // A 304 when a full snapshot is due: ask once more, without the ETag, rather than wait a whole round.
            reader.forget(board.slug());
            outcome = reader.read(board.slug());
            snapshot = decider.decide(board, outcome);
        }
        switch (outcome) {
            case FeedReader.Outcome.Failed failed -> log.warn("Reading {} failed: {}", board.id(), failed.reason());
            case FeedReader.Outcome.Incomplete incomplete ->
                    log.warn("Reading {} was incomplete: {}", board.id(), incomplete.reason());
            default -> {}
        }
        if (snapshot.isPresent()) {
            send(reader, board, snapshot.get());
        }
    }

    // Waits for the broker's acknowledgement, so a snapshot only counts as sent once Kafka has it.
    private void send(FeedReader reader, Board board, BoardSnapshot snapshot) throws Exception {
        try {
            kafka.send(TOPIC, snapshot.boardId(), JSON.writeValueAsString(snapshot)).get();
        } catch (Exception e) {
            // What the reader saw never arrived, so its ETag must not turn the next read into a 304.
            reader.forget(board.slug());
            throw e;
        }
        decider.sent(snapshot);
    }
}
