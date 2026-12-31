package io.github.airajena.nirnay.core;

import io.github.airajena.nirnay.core.Fact.Returned;
import io.github.airajena.nirnay.core.Fact.Settled;
import io.github.airajena.nirnay.core.Fact.Signal;
import java.util.Collection;
import java.util.Set;

/**
 * Everything we know about one instruction to a bank.
 *
 * <p>The facts are a set, so neither their order nor repeats can matter (G4).
 */
public record Attempt(Set<Fact> facts) {

    public Attempt {
        facts = Set.copyOf(facts);
    }

    public static Attempt of(Fact... facts) {
        return of(Set.of(facts));
    }

    public static Attempt of(Collection<? extends Fact> facts) {
        return new Attempt(Set.copyOf(facts));
    }

    /** The first rule that matches. The file is the bank's own record, so it beats every message. */
    public Ruling ruling() {
        if (isListed()) {
            return listedNet().isPositive() ? Ruling.FILE_SHOWS_PAYMENT : Ruling.FILE_SHOWS_RETURN;
        }
        if (has(Signal.CONFIRMED_NOT_PAID)) {
            return Ruling.BANK_CONFIRMED_NOT_PAID;
        }
        boolean provenNotPaid = facts.stream().anyMatch(fact -> fact instanceof Signal s && s.provesNotPaid());
        if (has(Signal.SUCCESS)) {
            return provenNotPaid ? Ruling.EVIDENCE_CONFLICTS : Ruling.BANK_REPORTED_SUCCESS;
        }
        return provenNotPaid ? Ruling.PROVEN_NOT_PAID : Ruling.NO_PROOF;
    }

    public Verdict verdict() {
        return ruling().verdict();
    }

    /**
     * The money that left the bank for this attempt, as far as we know.
     *
     * <p>It is negative while a file lists a return but not yet the payment it belongs to. Cutting it off at zero would
     * make our books differ from the bank's (G2).
     *
     * @param requested what we asked the bank to pay. The amount in a file wins over it (FR-12)
     */
    Money moved(Money requested) {
        if (isListed()) {
            return listedNet();
        }
        return verdict() == Verdict.PAID ? requested : Money.ZERO;
    }

    boolean has(Signal signal) {
        return facts.contains(signal);
    }

    /** Whether the bank says yes, its files say no, and no file is left that could settle it. */
    public boolean isDeadEnd() {
        return ruling() == Ruling.EVIDENCE_CONFLICTS && has(Signal.ABSENT);
    }

    private boolean isListed() {
        return facts.stream().anyMatch(fact -> !(fact instanceof Signal));
    }

    private Money listedNet() {
        return facts.stream()
                .map(fact -> switch (fact) {
                    case Settled(var _, var amount) -> amount;
                    case Returned(var _, var amount) -> amount.negated();
                    case Signal _ -> Money.ZERO;
                })
                .reduce(Money.ZERO, Money::plus);
    }
}
