package io.github.hvieira512.tacho.detector;

import io.github.hvieira512.tacho.domain.Detector;
import io.github.hvieira512.tacho.domain.Detector.Detection;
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
 * Snapshots in, job events out: reads {@code board.snapshots}, asks {@link Detector} what happened, remembers each
 * board in a state store and writes {@code job.events} keyed by job. A snapshot it can't use goes to the dead-letter
 * topic, so one bad message never stops the others.
 */
public final class DetectorTopology {

    static final String SNAPSHOTS = "board.snapshots";
    static final String EVENTS = "job.events";
    static final String DEAD_LETTERS = "dlq.board.snapshots";
    static final String STATES = "board-state";
    static final String ERROR_HEADER = "tacho.error";

    // A board's state lists every job id it ever had; the changelog must take as much as a snapshot can.
    private static final String EIGHT_MB = String.valueOf(8 * 1024 * 1024);
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private DetectorTopology() {}

    public static KStream<String, byte[]> define(StreamsBuilder builder) {
        builder.addStateStore(Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(STATES), Serdes.String(), Serdes.ByteArray())
                .withLoggingEnabled(Map.of(TopicConfig.MAX_MESSAGE_BYTES_CONFIG, EIGHT_MB)));

        KStream<String, byte[]> detected = builder.stream(SNAPSHOTS, Consumed.with(Serdes.String(), Serdes.ByteArray()))
                .process(Detect::new, Named.as("detect"), STATES);
        // Both sinks hang off the same processor, which forwards each record to one of them by name.
        detected.to(EVENTS, Produced.with(Serdes.String(), Serdes.ByteArray()).withName(EVENTS));
        detected.to(DEAD_LETTERS, Produced.with(Serdes.String(), Serdes.ByteArray()).withName(DEAD_LETTERS));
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
            Detection detection;
            try {
                BoardSnapshot snapshot = MAPPER.readValue(record.value(), BoardSnapshot.class);
                byte[] previous = states.get(snapshot.boardId());
                detection = previous == null
                        ? Detector.firstCheck(snapshot)
                        : Detector.check(MAPPER.readValue(previous, BoardState.class), snapshot);
            } catch (JacksonException | IllegalArgumentException e) {
                LOG.warn("Snapshot with key {} sent to {}: {}", record.key(), DEAD_LETTERS, e.getMessage());
                record.headers().add(ERROR_HEADER, String.valueOf(e.getMessage()).getBytes(StandardCharsets.UTF_8));
                context.forward(record, DEAD_LETTERS);
                return;
            }

            BoardState state = detection.state();
            states.put(state.boardId(), MAPPER.writeValueAsBytes(state));
            for (JobEvent event : detection.events()) {
                context.forward(new Record<>(event.jobId(), MAPPER.writeValueAsBytes(event), record.timestamp()), EVENTS);
            }
        }
    }
}
