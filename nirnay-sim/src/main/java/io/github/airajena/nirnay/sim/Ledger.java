package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** What Nirnay wrote down. Entries are only ever added. The {@link Checker} compares them with the bank's record. */
final class Ledger {

    /** The entries of one evaluation of one payout. */
    record Posting(Instant at, int payout, Map<Account, Money> entries) {}

    /** What a person says to have taken from the customer. Negative if the customer got something. */
    record Recovery(int payout, Money amount) {}

    private final List<Posting> postings = new ArrayList<>();
    private final List<Recovery> recoveries = new ArrayList<>();

    void post(Instant at, int payout, Map<Account, Money> entries) {
        postings.add(new Posting(at, payout, Map.copyOf(entries)));
    }

    void recovered(int payout, Money amount) {
        recoveries.add(new Recovery(payout, amount));
    }

    List<Posting> postings() {
        return List.copyOf(postings);
    }

    List<Recovery> recoveries() {
        return List.copyOf(recoveries);
    }
}
