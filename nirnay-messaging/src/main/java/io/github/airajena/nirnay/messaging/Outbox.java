package io.github.airajena.nirnay.messaging;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The table {@code outbox}. A message is a row in the same transaction as the change it tells about, so there is never
 * one without the other (ADR-010).
 */
public class Outbox {

    /** A message on its way to Kafka. */
    record Entry(long id, String topic, String key, String body) {}

    private final JdbcClient jdbc;
    private final MessageCodec codec;

    Outbox(JdbcClient jdbc, MessageCodec codec) {
        this.jdbc = jdbc;
        this.codec = codec;
    }

    /** Has to be called in the transaction of the change. */
    public void add(String topic, Message message, Instant now) {
        UUID id = Ids.next(now);
        jdbc.sql("""
                INSERT INTO outbox (topic, message_key, body, created_at)
                VALUES (:topic, :key, :body::JSONB, :now)
                """)
                .param("topic", topic)
                .param("key", message.key())
                .param("body", codec.encode(id, message, now))
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
    }

    /**
     * Locks the oldest messages that nobody else is publishing. It asks for "not published" and not for "after the last
     * one", because a smaller ID can become visible later than a larger one.
     */
    List<Entry> lockUnpublished(int limit) {
        return jdbc.sql("""
                SELECT id, topic, message_key, body::TEXT AS body FROM outbox
                 WHERE published_at IS NULL
                 ORDER BY id
                 LIMIT :limit
                   FOR UPDATE SKIP LOCKED
                """)
                .param("limit", limit)
                .query((row, _) -> new Entry(
                        row.getLong("id"), row.getString("topic"), row.getString("message_key"), row.getString("body")))
                .list();
    }

    void markPublished(List<Entry> entries, Instant now) {
        jdbc.sql("UPDATE outbox SET published_at = :now WHERE id IN (:ids)")
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("ids", entries.stream().map(Entry::id).toList())
                .update();
    }

    int deletePublishedBefore(Instant time) {
        return jdbc.sql("DELETE FROM outbox WHERE published_at < :time")
                .param("time", time.atOffset(ZoneOffset.UTC))
                .update();
    }

    /** How long the oldest unpublished message has been waiting. */
    public Duration delay(Instant now) {
        return jdbc.sql("SELECT created_at FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT 1")
                .query((row, _) -> row.getObject(1, OffsetDateTime.class))
                .optional()
                .map(oldest -> Duration.between(oldest.toInstant(), now))
                .orElse(Duration.ZERO);
    }
}
