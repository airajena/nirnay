package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import io.github.airajena.nirnay.sim.bank.Timeline;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The time of the banks. It can run faster than ours, so that a request which wanders for six hours does not need six
 * hours of a test. The business day is separate: it follows our calendar, and can be closed early by hand.
 */
final class BankClock implements Timeline, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(BankClock.class);

    private final Clock ours;
    private final Instant start;
    private final int speed;
    private final ScheduledExecutorService alarm = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("bank-clock").daemon().factory());
    private final AtomicInteger planned = new AtomicInteger();
    private final Map<LocalDate, Instant> closedByHand = new HashMap<>();
    private int daysAhead;

    BankClock(Clock ours, int speed) {
        this.ours = ours;
        this.start = ours.instant();
        this.speed = speed;
    }

    @Override
    public Instant now() {
        return atBank(ours.instant());
    }

    /** Translates one of our times. */
    Instant atBank(Instant time) {
        return start.plus(Duration.between(start, time).multipliedBy(speed));
    }

    @Override
    public void after(Duration delay, Runnable action) {
        planned.incrementAndGet();
        var _ = alarm.schedule(
                () -> Thread.ofVirtual().start(() -> {
                    try {
                        action.run();
                    } catch (RuntimeException e) {
                        LOG.error("a planned event failed", e);
                    } finally {
                        planned.decrementAndGet();
                    }
                }),
                delay.dividedBy(speed).toNanos(),
                TimeUnit.NANOSECONDS);
    }

    /** How many things will still happen without anybody asking. With zero, the bank has come to rest. */
    int planned() {
        return planned.get();
    }

    @Override
    public synchronized LocalDate businessDate() {
        return ourDate().plusDays(daysAhead);
    }

    /** Ends the business day now, and returns it. */
    synchronized LocalDate closeDay() {
        LocalDate day = businessDate();
        closedByHand.put(day, now());
        daysAhead++;
        return day;
    }

    /** When a past business day ended. */
    synchronized Instant endOf(LocalDate day) {
        Instant byHand = closedByHand.get(day);
        return byHand != null
                ? byHand
                : atBank(day.plusDays(1)
                        .minusDays(daysAhead)
                        .atStartOfDay(SimulatedBank.ZONE)
                        .toInstant());
    }

    private LocalDate ourDate() {
        return LocalDate.ofInstant(ours.instant(), SimulatedBank.ZONE);
    }

    @Override
    public void close() {
        alarm.shutdownNow();
    }
}
