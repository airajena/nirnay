package io.github.airajena.nirnay.sim.bank;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

/** The time as one bank sees it. It may be simulated, or run faster than ours. */
public interface Timeline {

    Instant now();

    void after(Duration delay, Runnable action);

    /** The day whose file gets the payments made now. */
    default LocalDate businessDate() {
        return LocalDate.ofInstant(now(), SimulatedBank.ZONE);
    }
}
