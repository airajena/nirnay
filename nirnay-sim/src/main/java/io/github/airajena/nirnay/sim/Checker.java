package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.SimulatedWorld.Contact;
import io.github.airajena.nirnay.sim.SimulatedWorld.Result;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Compares what the bank really did with what Nirnay wrote down.
 *
 * <p>It knows no rule of {@code nirnay-core} and never asks Nirnay what it believes. Otherwise it could be wrong in the
 * same way as the thing it checks.
 */
final class Checker {

    private static final Duration FIRST_CHECK_AFTER = Duration.ofSeconds(90);
    private static final int MOST_CHECKS = 3;

    record Violation(String guarantee, int payout, String detail) {
        @Override
        public String toString() {
            return guarantee + " broken for payout " + payout + ": " + detail;
        }
    }

    private final Money amount;
    private final Money riskLimit;
    private final boolean bankKeepsItsWord;
    private final List<Violation> violations = new ArrayList<>();

    private Checker(Money amount, Money riskLimit, boolean bankKeepsItsWord) {
        this.amount = amount;
        this.riskLimit = riskLimit;
        this.bankKeepsItsWord = bankKeepsItsWord;
    }

    /**
     * Checks a finished run, in which people had the time to close every case.
     *
     * @param bankKeepsItsWord false if the bank gave wrong answers. Then nobody can promise G1
     */
    static List<Violation> check(
            List<? extends Result<?>> results, Ledger ledger, Money amount, Money riskLimit, boolean bankKeepsItsWord) {
        Checker checker = new Checker(amount, riskLimit, bankKeepsItsWord);
        for (int payout = 0; payout < results.size(); payout++) {
            checker.checkContacts(payout, results.get(payout));
            checker.checkBooks(payout, results.get(payout), ledger);
        }
        checker.checkRiskLimit(ledger.postings());
        return List.copyOf(checker.violations);
    }

    private void checkContacts(int payout, Result<?> result) {
        if (bankKeepsItsWord && result.payments() > 1) {
            report("G1", payout, "paid " + result.payments() + " times");
        }
        Map<Reference, List<Contact>> sent = byReference(result.sent());
        sent.forEach((reference, requests) -> {
            if (requests.size() > 1) {
                report("FR-20", payout, reference + " was sent " + requests.size() + " times");
            }
        });
        byReference(result.asked()).forEach((reference, checks) -> {
            if (checks.size() > MOST_CHECKS) {
                report("G5", payout, reference + " was checked " + checks.size() + " times");
            }
            Contact request = sent.getOrDefault(reference, checks).getFirst();
            Duration wait = Duration.between(request.at(), checks.getFirst().at());
            if (wait.compareTo(FIRST_CHECK_AFTER) < 0) {
                report("G5", payout, reference + " was checked after " + wait);
            }
        });
    }

    private void checkBooks(int payout, Result<?> result, Ledger ledger) {
        Map<Account, Money> balances = new HashMap<>();
        for (Ledger.Posting posting : ledger.postings()) {
            if (posting.payout() == payout) {
                posting.entries().forEach((account, change) -> balances.merge(account, change, Money::plus));
                Money sum = posting.entries().values().stream().reduce(Money.ZERO, Money::plus);
                if (!sum.isZero()) {
                    report("G3", payout, "a posting adds up to " + sum);
                }
            }
        }
        Money bank = balances.getOrDefault(Account.BANK, Money.ZERO);
        if (!bank.equals(result.reallyMoved().negated())) {
            report("G2", payout, "the books say " + bank.negated() + ", the bank moved " + result.reallyMoved());
        }

        Money recovered = ledger.recoveries().stream()
                .filter(recovery -> recovery.payout() == payout)
                .map(Ledger.Recovery::amount)
                .reduce(Money.ZERO, Money::plus);
        Money charged = balances.getOrDefault(Account.CUSTOMER, Money.ZERO).minus(recovered);
        if (!charged.isZero() && !charged.equals(amount)) {
            report("G3", payout, "people recovered " + recovered + ", but the books do not show it");
        }

        for (Account open : List.of(Account.HOLD, Account.RISK)) {
            Money left = balances.getOrDefault(open, Money.ZERO);
            if (!left.isZero()) {
                report("G7", payout, left + " is left on " + open + ", and nobody works on it");
            }
        }
    }

    /** Follows the open risk over time. Only refunds have to respect the limit, because losses are not a choice. */
    private void checkRiskLimit(List<Ledger.Posting> postings) {
        Map<Integer, Money> riskOf = new HashMap<>();
        for (Ledger.Posting posting : postings) {
            Money change = posting.entries().getOrDefault(Account.RISK, Money.ZERO);
            Money risk = riskOf.merge(posting.payout(), change, Money::plus);
            boolean customerGotMoney =
                    posting.entries().getOrDefault(Account.CUSTOMER, Money.ZERO).isNegative();
            if (customerGotMoney && change.isPositive() && risk.isPositive()) {
                Money used = riskOf.values().stream().filter(Money::isPositive).reduce(Money.ZERO, Money::plus);
                if (used.compareTo(riskLimit) > 0) {
                    report("G6", posting.payout(), "a refund raised the money at risk to " + used);
                }
            }
        }
    }

    private static Map<Reference, List<Contact>> byReference(List<Contact> contacts) {
        return contacts.stream().collect(Collectors.groupingBy(Contact::reference));
    }

    private void report(String guarantee, int payout, String detail) {
        violations.add(new Violation(guarantee, payout, detail));
    }
}
