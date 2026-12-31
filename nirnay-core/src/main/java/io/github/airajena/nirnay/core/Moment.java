package io.github.airajena.nirnay.core;

/**
 * What the clock says about a payout. The rules have no clock of their own, so the caller answers these questions.
 *
 * @param canStillRetry whether there is time left for a new attempt
 * @param deadlinePassed whether the customer should have an outcome by now
 */
public record Moment(boolean canStillRetry, boolean deadlinePassed) {

    public static final Moment EARLY = new Moment(true, false);
    /** Too late for a new attempt, but the deadline has not passed. */
    public static final Moment LATE = new Moment(false, false);

    public static final Moment AFTER_DEADLINE = new Moment(false, true);

    public Moment {
        if (canStillRetry && deadlinePassed) {
            throw new IllegalArgumentException("a new attempt after the deadline makes no sense");
        }
    }
}
