package io.github.airajena.nirnay.sim.bank;

import io.github.airajena.nirnay.core.BankProfile;
import java.time.Duration;

/** The four kinds of banks (docs/09 §3). They differ in what makes a second payment possible. */
public enum BankType {
    /** Recognises a repeated reference for ever. */
    A(Duration.ofDays(365), false),
    /** Recognises it for five minutes, and then pays again. */
    B(Duration.ofMinutes(5), false),
    /** Pays every request, but rejects expired ones. */
    C(Duration.ZERO, true),
    /** Pays every request. */
    D(Duration.ZERO, false);

    /** Longer than any request travels in the simulation. */
    public static final Duration MAX_WANDER = Duration.ofHours(6);

    private final Duration remembersReferencesFor;
    private final boolean honoursExpiry;

    BankType(Duration remembersReferencesFor, boolean honoursExpiry) {
        this.remembersReferencesFor = remembersReferencesFor;
        this.honoursExpiry = honoursExpiry;
    }

    Duration remembersReferencesFor() {
        return remembersReferencesFor;
    }

    boolean honoursExpiry() {
        return honoursExpiry;
    }

    /** What we know about this bank. It is true: the simulated banks follow their profile. */
    public BankProfile profile() {
        return new BankProfile(honoursExpiry, Duration.ofMinutes(1), Duration.ofMinutes(1), MAX_WANDER);
    }
}
