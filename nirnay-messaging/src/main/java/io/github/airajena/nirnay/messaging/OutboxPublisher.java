package io.github.airajena.nirnay.messaging;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Brings messages from the outbox to Kafka.
 *
 * <p>A crash after Kafka has a message and before we have written that down means that the message is sent again. So
 * every message arrives at least once, and receivers have to accept repeats.
 */
public class OutboxPublisher {

    /** Sends one message. The result completes when Kafka has stored it. */
    @FunctionalInterface
    public interface Sender {
        CompletableFuture<?> send(String topic, String key, String body);
    }

    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final int BATCH = 200;
    private static final Duration KEEP_PUBLISHED = Duration.ofDays(7);

    private final Outbox outbox;
    private final Sender sender;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private boolean failing;

    OutboxPublisher(Outbox outbox, Sender sender, TransactionTemplate transaction, Clock clock) {
        this.outbox = outbox;
        this.sender = sender;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${nirnay.messaging.poll-every:100ms}")
    void publishAll() {
        try {
            while (publishBatch() == BATCH) {
                // There is probably more.
            }
            failing = false;
        } catch (RuntimeException e) {
            // Nothing is lost: the messages stay in the table. One line per outage is enough.
            if (!failing) {
                LOG.warn("cannot publish messages, trying again until it works: {}", e.toString());
            }
            failing = true;
        }
    }

    /**
     * Publishes some messages and returns how many. The rows stay locked meanwhile, so that a second copy of the
     * service takes others. No payout is locked by this transaction.
     */
    int publishBatch() {
        return Objects.requireNonNull(transaction.execute(_ -> {
            List<Outbox.Entry> entries = outbox.lockUnpublished(BATCH);
            if (!entries.isEmpty()) {
                CompletableFuture.allOf(entries.stream()
                                .map(entry -> sender.send(entry.topic(), entry.key(), entry.body()))
                                .toArray(CompletableFuture[]::new))
                        .join();
                outbox.markPublished(entries, clock.instant());
            }
            return entries.size();
        }));
    }

    @Scheduled(fixedDelayString = "1h")
    void deleteOld() {
        outbox.deletePublishedBefore(clock.instant().minus(KEEP_PUBLISHED));
    }
}
