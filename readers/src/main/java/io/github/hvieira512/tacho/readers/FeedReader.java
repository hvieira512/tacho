package io.github.hvieira512.tacho.readers;

import io.github.hvieira512.tacho.events.BoardSnapshot;
import java.util.List;

/**
 * Reads one board on one hiring system. A new hiring system arrives as a new implementation.
 *
 * <p>An implementation never reports {@link Outcome.Complete} unless it saw the whole list: a feed it can't read is
 * {@link Outcome.Incomplete} or {@link Outcome.Failed}, never an empty list, so "no jobs" and "couldn't tell" stay apart.
 */
public interface FeedReader {

    /** @param board the board's name on its hiring system, e.g. a Greenhouse slug */
    Outcome read(String board);

    /**
     * Forgets anything kept from earlier reads of this board, so the next read returns the whole list instead of
     * {@link Outcome.Unchanged}. For when the caller lost what it read last time.
     */
    default void forget(String board) {}

    sealed interface Outcome {

        /** The whole job list, as the board shows it now. */
        record Complete(List<BoardSnapshot.Job> jobs) implements Outcome {
            public Complete {
                jobs = List.copyOf(jobs);
            }
        }

        /** The board answered that nothing changed since the last complete read. */
        record Unchanged() implements Outcome {}

        /**
         * The board answered with its feed, but not a list we can trust to be whole. The jobs that could be read may
         * post and change jobs, but never close one.
         */
        record Incomplete(List<BoardSnapshot.Job> jobs, String reason) implements Outcome {
            public Incomplete {
                jobs = List.copyOf(jobs);
            }
        }

        /** No usable answer: refused, unreachable, an error status, or something that isn't the feed. */
        record Failed(String reason) implements Outcome {}
    }
}
