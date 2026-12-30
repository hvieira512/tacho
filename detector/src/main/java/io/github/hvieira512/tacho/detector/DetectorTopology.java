package io.github.hvieira512.tacho.detector;

import io.github.hvieira512.tacho.domain.Detector;
import io.github.hvieira512.tacho.domain.Detector.Detection;
import io.github.hvieira512.tacho.events.BoardEvent;
import io.github.hvieira512.tacho.events.BoardSnapshot;
import io.github.hvieira512.tacho.events.BoardState;
import io.github.hvieira512.tacho.events.JobEvent;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.apache.kafka.streams.processor.api.Processor;
import org.apache.kafka.streams.processor.api.ProcessorContext;
import org.apache.kafka.streams.processor.api.Record;
import org.apache.kafka.streams.state.KeyValueStore;
import org.apache.kafka.streams.state.Stores;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Snapshots in, events out: reads {@code board.snapshots}, asks {@link Detector} what happened, remembers each board
 * in a state store, and writes {@code job.events} keyed by job, {@code board.events} keyed by board, and the board's
 * latest status to the compacted {@code board.status}, all in the same transaction. A snapshot it can't use goes to
 * the dead-letter topic, so one bad message never stops the others.
 */
public final class DetectorTopology {

    static final String SNAPSHOTS = "board.snapshots";
    static final String EVENTS = "job.events";
    static final String BOARD_EVENTS = "board.events";
    static final String BOARD_STATUS = "board.status";
    static final String DEAD_LETTERS = "dlq.board.snapshots";
    static final String STATES = "board-state";
    static final String ERROR_HEADER = "tacho.error";

    // A board's state lists every job id it ever had and each job's last facts (about 400 bytes a job); the changelog
    // must take as much as a snapshot can.
    private static final String EIGHT_MB = String.valueOf(8 * 1024 * 1024);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private DetectorTopology() {}

    public static KStream<String, byte[]> define(StreamsBuilder builder) {
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(STATES), Serdes.String(), Serdes.ByteArray())
                .withLoggingEnabled(Map.of(TopicConfig.MAX_MESSAGE_BYTES_CONFIG, EIGHT_MB)));

        KStream<String, byte[]> detected = builder.stream(SNAPSHOTS, Consumed.with(Serdes.String(), Serdes.ByteArray()))
                .process(Detect::new, Named.as("detect"), STATES);
        // Every sink hangs off the same processor, which forwards each record to one of them by name.
        for (String topic : new String[] {EVENTS, BOARD_EVENTS, BOARD_STATUS, DEAD_LETTERS}) {
            detected.to(topic, Produced.with(Serdes.String(), Serdes.ByteArray()).withName(topic));
        }
        return detected;
    }

    private static final class Detect implements Processor<String, byte[], String, byte[]> {

        private static final Logger LOG = LoggerFactory.getLogger(Detect.class);

        private ProcessorContext<String, byte[]> context;
        private KeyValueStore<String, byte[]> states;

        @Override
        public void init(ProcessorContext<String, byte[]> context) {
            this.context = context;
            this.states = context.getStateStore(STATES);
        }

        @Override
        public void process(Record<String, byte[]> record) {
            BoardSnapshot snapshot;
            try {
                snapshot = MAPPER.readValue(record.value(), BoardSnapshot.class);
            } catch (JacksonException | IllegalArgumentException e) {
                deadLetter(record, "unreadable snapshot: " + e.getMessage());
                return;
            }
            // The key decides the partition, and so which store holds the board; a mismatch would split its state.
            if (!snapshot.boardId().equals(record.key())) {
                deadLetter(record, "key " + record.key() + " is not the snapshot's boardId " + snapshot.boardId());
                return;
            }

            // Read outside the try on purpose: a stored state we can't read is our bug, not the snapshot's, and must stop
            // the detector instead of quietly dead-lettering every snapshot of the board.
            byte[] stored = states.get(snapshot.boardId());
            BoardState previous = stored == null ? null : MAPPER.readValue(stored, BoardState.class);

            Detection detection;
            try {
                detection = previous == null ? Detector.firstCheck(snapshot) : Detector.check(previous, snapshot);
            } catch (IllegalArgumentException e) {
                deadLetter(record, "rejected snapshot: " + e.getMessage());
                return;
            }

            BoardState state = detection.state();
            states.put(state.boardId(), MAPPER.writeValueAsBytes(state));
            for (JobEvent event : detection.events()) {
                context.forward(new Record<>(event.jobId(), MAPPER.writeValueAsBytes(event), record.timestamp()), EVENTS);
            }
            for (BoardEvent event : detection.boardEvents()) {
                context.forward(new Record<>(event.boardId(), MAPPER.writeValueAsBytes(event), record.timestamp()), BOARD_EVENTS);
            }
            // After every check, changed or not: the topic is compacted, so only the newest per board is kept.
            context.forward(new Record<>(state.boardId(), MAPPER.writeValueAsBytes(detection.status()), record.timestamp()), BOARD_STATUS);
        }

        private void deadLetter(Record<String, byte[]> record, String reason) {
            LOG.warn("Snapshot with key {} sent to {}: {}", record.key(), DEAD_LETTERS, reason);
            record.headers().add(ERROR_HEADER, reason.getBytes(StandardCharsets.UTF_8));
            context.forward(record, DEAD_LETTERS);
        }
    }
}
