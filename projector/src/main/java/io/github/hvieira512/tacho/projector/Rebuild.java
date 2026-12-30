package io.github.hvieira512.tacho.projector;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Proves the read model is disposable: replays {@code job.events} from the start into the {@code rebuild} schema,
 * with the same {@link Projection} the live projector uses, then compares every row with {@code read}.
 */
final class Rebuild {

    private static final Logger log = LoggerFactory.getLogger(Rebuild.class);
    // consumer_offset is compared too: two copies built from different stretches of the log could differ for a
    // reason that says nothing about the projection, so they must have read the same events first.
    private static final List<String> TABLES = List.of("job", "job_event", "consumer_offset");
    // recorded_at is when the row was written, not something the events say, so it always differs.
    private static final Map<String, String> COLUMNS = Map.of(
            "job", "*",
            "job_event", "job_id, version, type, detected_at, summary",
            "consumer_offset", "*");

    private Rebuild() {}

    /** Throws, listing what differs, unless the replay matches the live tables exactly. */
    static void run(JdbcTemplate jdbc, Projector projector) {
        jdbc.execute("truncate rebuild.job, rebuild.job_event, rebuild.consumer_offset");
        projector.runToEnd();
        List<String> differences = differences(jdbc);
        if (!differences.isEmpty()) {
            throw new IllegalStateException("The rebuild differs from the live tables in %d rows:%n%s"
                    .formatted(differences.size(), String.join(System.lineSeparator(), differences)));
        }
        for (String table : TABLES) {
            log.info("Rebuild matches read.{}: {} rows", table, jdbc.queryForObject(
                    "select count(*) from rebuild." + table, Long.class));
        }
    }

    /** Every row in one schema and not the other, every column the events explain compared. */
    private static List<String> differences(JdbcTemplate jdbc) {
        List<String> differences = new ArrayList<>();
        for (String table : TABLES) {
            for (String[] sides : new String[][] {{"read", "rebuild"}, {"rebuild", "read"}}) {
                String columns = COLUMNS.get(table);
                String sql = "select %s from %s.%s except select %s from %s.%s"
                        .formatted(columns, sides[0], table, columns, sides[1], table);
                jdbc.queryForList(sql).forEach(row ->
                        differences.add("only in %s.%s: %s".formatted(sides[0], table, row)));
            }
        }
        return differences;
    }
}
