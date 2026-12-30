package io.github.hvieira512.tacho.alerts;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Reads {@code job.events}, holds the alerts that match the profile, and pushes them to the phone. Connects as
 * {@code tacho_alerts}; set {@code SPRING_DATASOURCE_URL}, {@code SPRING_DATASOURCE_USERNAME},
 * {@code SPRING_DATASOURCE_PASSWORD}, {@code KAFKA_BOOTSTRAP_SERVERS}, {@code VAPID_PUBLIC_KEY} and
 * {@code VAPID_PRIVATE_KEY}.
 */
@SpringBootApplication
@EnableScheduling
public class AlertsApplication {

    static final String TOPIC = "job.events";

    public static void main(String[] args) {
        var application = new SpringApplication(AlertsApplication.class);
        // Our own hook below ends the poll loop first; only then does main close the context and the database pool.
        application.setRegisterShutdownHook(false);
        try (var context = application.run(args)) {
            String bootstrapServers = context.getEnvironment().getRequiredProperty("kafka.bootstrap-servers");
            var consumer = new AlertsConsumer(bootstrapServers, TOPIC, context.getBean(Alerting.class));
            Thread main = Thread.currentThread();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                consumer.stop();
                try {
                    main.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            consumer.run();
        }
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    WebPush webPush(@Value("${vapid.public-key}") String publicKey, @Value("${vapid.private-key}") String privateKey,
            // Push services ask for a way to reach the sender; the project's page, not a person's address.
            @Value("${tacho.alerts.vapid-subject:https://github.com/hvieira512/tacho}") String subject) {
        return new WebPush(publicKey, privateKey, subject);
    }
}
