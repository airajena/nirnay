package io.github.airajena.nirnay.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

/** What both services measure about themselves (docs/11 §1). */
public class MessagingMetrics {

    private record Measured(Duration outboxDelay, Duration clockDifference, Instant at) {}

    private final Outbox outbox;
    private final JdbcClient jdbc;
    private final MeterRegistry registry;
    private final Clock clock;
    private volatile Measured last;

    MessagingMetrics(Outbox outbox, JdbcClient jdbc, MeterRegistry registry, Clock clock) {
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.registry = registry;
        this.clock = clock;
        this.last = new Measured(Duration.ZERO, Duration.ZERO, clock.instant());
        Gauge.builder("nirnay.outbox.oldest.seconds", () -> seconds(last.outboxDelay()))
                .description("How long the oldest message has been waiting for Kafka")
                .register(registry);
        Gauge.builder("nirnay.clock.difference.seconds", () -> seconds(last.clockDifference()))
                .description("Between this service and the database")
                .register(registry);
        // If the database cannot be reached, all gauges keep their last value. This one shows how old they are.
        Gauge.builder("nirnay.measured.timestamp.seconds", () -> last.at().toEpochMilli() / 1000.0)
                .description("When the values from the database were read")
                .register(registry);
        // A counter that first appears with 1 looks as if it had never grown.
        List.of(Topics.BANK_COMMANDS, Topics.BANK_FACTS).forEach(this::dead);
    }

    @Scheduled(fixedDelayString = "${nirnay.metrics.every:15s}")
    void measure() {
        Instant before = clock.instant();
        Instant database = jdbc.sql("SELECT clock_timestamp()")
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
        Instant after = clock.instant();
        // The database looked at its clock somewhere in between, and that is no difference.
        Duration difference = database.isBefore(before)
                ? Duration.between(database, before)
                : database.isAfter(after) ? Duration.between(after, database) : Duration.ZERO;
        last = new Measured(outbox.delay(after), difference, after);
    }

    /** Messages that went to the dead topic, because nobody can read or use them. */
    Counter dead(String topic) {
        return Counter.builder("nirnay.dead.messages").tag("topic", topic).register(registry);
    }

    private static double seconds(Duration duration) {
        return duration.toMillis() / 1000.0;
    }
}
