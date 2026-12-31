package io.github.airajena.nirnay.core;

import java.util.List;

/**
 * A payout with everything we know and everything we decided. This is the whole input of the rules.
 *
 * @param amount what the client asked us to pay
 * @param attempts in the order in which they were created
 */
public record Payout(Money amount, List<Attempt> attempts, Decisions decisions) {

    public Payout {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("a payout needs a positive amount, not " + amount);
        }
        attempts = List.copyOf(attempts);
    }

    /** The money that left the bank, over all attempts. */
    public Money moved() {
        return attempts.stream().map(attempt -> attempt.moved(amount)).reduce(Money.ZERO, Money::plus);
    }

    public boolean isPaid() {
        return attempts.stream().anyMatch(attempt -> attempt.verdict() == Verdict.PAID);
    }

    public boolean isInDoubt() {
        return attempts.stream().anyMatch(attempt -> attempt.verdict().isInDoubt());
    }
}
