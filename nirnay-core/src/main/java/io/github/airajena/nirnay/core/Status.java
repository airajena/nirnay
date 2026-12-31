package io.github.airajena.nirnay.core;

/** What a client sees. */
public enum Status {
    /** Not known yet. The money is held. */
    PROCESSING,
    PAID,
    /** Not paid. The money is back. */
    FAILED,
    /** Paid, then returned by the bank. The money is back. */
    RETURNED,
    /** The money is back, but at that time we did not know the outcome, or the bank paid after all. */
    REFUNDED,
    /** Not known, and a person is working on it. The money is held. */
    IN_REVIEW
}
