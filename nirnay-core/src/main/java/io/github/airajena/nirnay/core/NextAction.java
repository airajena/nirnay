package io.github.airajena.nirnay.core;

/** What has to be done now. After each action the payout is evaluated again. */
public enum NextAction {
    WAIT,
    /** Create the next attempt and send it. */
    CREATE_ATTEMPT,
    /** The bank did not pay. Give the customer the money back. */
    GIVE_BACK,
    /**
     * Give the customer the money back without knowing whether the bank paid. Allowed only if the bank's risk limit has
     * room. Otherwise a person has to look (G6).
     */
    REFUND_IN_DOUBT
}
