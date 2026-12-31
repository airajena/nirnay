package io.github.airajena.nirnay.core;

/** What we believe happened to an attempt. */
public enum Verdict {
    PAID,
    NOT_PAID,
    /** Paid, and all of it came back. */
    RETURNED,
    /** The evidence contradicts itself. */
    CONFLICT,
    /** No evidence yet. */
    UNKNOWN;

    /** Whether the money may or may not have moved. */
    public boolean isInDoubt() {
        return this == CONFLICT || this == UNKNOWN;
    }
}
