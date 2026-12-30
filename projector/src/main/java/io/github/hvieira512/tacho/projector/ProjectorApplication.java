package io.github.hvieira512.tacho.projector;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Reads {@code job.events} and keeps {@code read.job} up to date. Connects as {@code tacho_projector}; set
 * {@code SPRING_DATASOURCE_URL}, {@code SPRING_DATASOURCE_USERNAME}, {@code SPRING_DATASOURCE_PASSWORD} and
 * {@code KAFKA_BOOTSTRAP_SERVERS}.
 */
@SpringBootApplication
// The entities and repositories live in the persistence module's package.
@AutoConfigurationPackage(basePackages = "io.github.hvieira512.tacho.persistence")
public class ProjectorApplication {

    static final String TOPIC = "job.events";

    public static void main(String[] args) {
        var application = new SpringApplication(ProjectorApplication.class);
        // Our own hook below ends the poll loop first; only then does main close the context and the database pool.
        application.setRegisterShutdownHook(false);
        try (var context = application.run(args)) {
            String bootstrapServers = context.getEnvironment().getRequiredProperty("kafka.bootstrap-servers");
            var projector = new Projector(bootstrapServers, TOPIC, context.getBean(Projection.class));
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
