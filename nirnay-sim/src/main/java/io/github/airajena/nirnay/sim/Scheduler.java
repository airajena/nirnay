package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.sim.bank.Timeline;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.PriorityQueue;

/** The clock of the simulated world. Time stands still while an event runs, and then jumps to the next one. */
final class Scheduler implements Timeline {

    /** Far more than any honest run needs. Without it, two events that keep planning each other would run for ever. */
    private static final long MOST_EVENTS = 100_000;

    private record Event(Instant at, long number, Runnable action) {}

    // Events at the same instant run in the order in which they were planned, so a run never depends on chance.
    private final PriorityQueue<Event> events =
            new PriorityQueue<>(Comparator.comparing(Event::at).thenComparingLong(Event::number));

    private Instant now;
    private long planned;

    Scheduler(Instant start) {
        this.now = start;
    }

    @Override
    public Instant now() {
        return now;
    }

    @Override
    public void after(Duration delay, Runnable action) {
        at(now.plus(delay), action);
    }

    void at(Instant time, Runnable action) {
        if (time.isBefore(now)) {
            throw new IllegalArgumentException("cannot plan an event for the past: " + time + " is before " + now);
        }
        if (planned == MOST_EVENTS) {
            throw new IllegalStateException("this run does not come to an end");
        }
        events.add(new Event(time, planned++, action));
    }

    void runUntilNothingIsLeft() {
        for (Event event = events.poll(); event != null; event = events.poll()) {
            now = event.at();
            event.action().run();
        }
    }
}
