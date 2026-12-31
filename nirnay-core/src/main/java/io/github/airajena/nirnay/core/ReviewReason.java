package io.github.airajena.nirnay.core;

/** Why a person is needed. */
public enum ReviewReason {
    /** The bank reported a success, but it is in no file that could list it. */
    NO_FILE_WILL_SETTLE_IT,
    /** The outcome is known, and we lost money. */
    MONEY_AT_RISK,
    /** The outcome is known, and we hold money that is not ours. */
    MONEY_OWED,
    /** The deadline passed in doubt, and there was no room in the risk limit to give the money back. */
    DEADLINE_MISSED
}
