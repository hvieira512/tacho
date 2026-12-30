package io.github.hvieira512.tacho.detector;

import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.KStream;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.EnableKafkaStreams;

/** The change detector: Spring Boot starts and stops the Kafka Streams app defined in {@link DetectorTopology}. */
@SpringBootApplication
@EnableKafkaStreams
public class DetectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(DetectorApplication.class, args);
    }

    @Bean
    KStream<String, byte[]> detector(StreamsBuilder builder) {
        return DetectorTopology.define(builder);
    }
}
