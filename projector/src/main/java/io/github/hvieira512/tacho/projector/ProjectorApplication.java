package io.github.hvieira512.tacho.projector;

import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reads {@code job.events} and keeps {@code read.job} up to date. Connects as {@code tacho_projector}; set
 * {@code SPRING_DATASOURCE_URL}, {@code SPRING_DATASOURCE_USERNAME}, {@code SPRING_DATASOURCE_PASSWORD} and
 * {@code KAFKA_BOOTSTRAP_SERVERS}.
 *
 * <p>Started with the argument {@code rebuild}, it instead replays every event into the {@code rebuild} schema,
 * compares it with {@code read}, and exits non-zero if they differ (see {@link Rebuild}).
 */
@SpringBootApplication
// The entities and repositories live in the persistence module's package.
@AutoConfigurationPackage(basePackages = "io.github.hvieira512.tacho.persistence")
public class ProjectorApplication {

    static final String TOPIC = "job.events";
    /** Which schema the entities and their queries use; the only thing a rebuild changes about the projection. */
    static final String SCHEMA = "spring.jpa.properties.hibernate.default_schema";

    public static void main(String[] args) {
        boolean rebuild = List.of(args).contains("rebuild");
        var application = new SpringApplication(ProjectorApplication.class);
        application.setDefaultProperties(Map.of(SCHEMA, rebuild ? "rebuild" : "read"));
        // Our own hook below ends the poll loop first; only then does main close the context and the database pool.
        application.setRegisterShutdownHook(false);
        try (var context = application.run(args)) {
            String bootstrapServers = context.getEnvironment().getRequiredProperty("kafka.bootstrap-servers");
            var projector = new Projector(bootstrapServers, TOPIC, context.getBean(Projection.class));
            if (rebuild) {
                // No graceful stop needed: an interrupted rebuild leaves only the rebuild schema half full, and the
                // next one empties it first. A difference throws, so the program exits non-zero.
                Rebuild.run(context.getBean(JdbcTemplate.class), projector);
                return;
            }
            Thread main = Thread.currentThread();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                projector.stop();
                try {
                    main.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            // Runs until stopped or an event can't be applied. Even a hard kill mid-event is safe: the row and the
            // offset are one transaction, so the next start picks up exactly where the last commit left off.
            projector.run();
        }
    }
}
