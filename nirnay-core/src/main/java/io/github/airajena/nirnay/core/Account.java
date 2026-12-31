package io.github.airajena.nirnay.core;

/** The accounts that a payout can touch. */
public enum Account {
    CUSTOMER,
    /** Taken from the customer, not yet at the bank. */
    HOLD,
    BANK,
    /** Losses that a person accepted. */
    LOSS,
    /** Above zero: our money at stake. Below zero: somebody else's money in our hands. */
    RISK
}
