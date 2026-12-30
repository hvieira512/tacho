package io.github.hvieira512.tacho.persistence;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** The next Kafka offset to read in one partition: one row of {@code consumer_offset}, in the schema the program picks. */
@Entity
@Table(name = "consumer_offset")
@IdClass(ConsumerOffset.Key.class)
public class ConsumerOffset {

    public record Key(String topic, int partition) {}

    @Id
    private String topic;
    @Id
    private int partition;
    private long nextOffset;

    protected ConsumerOffset() {
        // for JPA
    }

    public ConsumerOffset(String topic, int partition, long nextOffset) {
        this.topic = topic;
        this.partition = partition;
        this.nextOffset = nextOffset;
    }

    public long getNextOffset() { return nextOffset; }
}
