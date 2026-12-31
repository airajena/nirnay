package io.github.airajena.nirnay.core;

/**
 * What we chose to do about a payout. Decisions are stored like facts, because later evidence must not undo them.
 *
 * @param givenBack whether the customer has the money back
 * @param recovered taken from the customer after a loss. Negative if we paid the customer what we owed
 * @param writtenOff losses that a person accepted
 */
public record Decisions(boolean givenBack, Money recovered, Money writtenOff) {

    public static final Decisions NONE = new Decisions(false, Money.ZERO, Money.ZERO);

    public Decisions {
        if (writtenOff.isNegative()) {
            throw new IllegalArgumentException("a write-off cannot be negative: " + writtenOff);
        }
    }

    public Decisions giveBack() {
        return new Decisions(true, recovered, writtenOff);
    }

    public Decisions recover(Money amount) {
        return new Decisions(givenBack, recovered.plus(amount), writtenOff);
    }

    public Decisions writeOff(Money amount) {
        return new Decisions(givenBack, recovered, writtenOff.plus(amount));
    }
}
