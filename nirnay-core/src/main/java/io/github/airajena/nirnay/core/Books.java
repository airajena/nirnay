package io.github.airajena.nirnay.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * The balance of every account for one payout. Positive is a debit, negative a credit.
 *
 * <p>{@link #target} says what the books should be. What has to be posted is the difference to what they are, so no
 * situation needs a posting of its own, and doing the same thing twice posts nothing (design §5).
 */
public final class Books {

    public static final Books EMPTY = new Books(new EnumMap<>(Account.class));

    private final Map<Account, Money> balances;

    private Books(EnumMap<Account, Money> balances) {
        this.balances = Collections.unmodifiableMap(balances);
    }

    /** What the books of this payout should say. */
    public static Books target(Payout payout) {
        Decisions decisions = payout.decisions();
        Money customer = (decisions.givenBack() ? Money.ZERO : payout.amount()).plus(decisions.recovered());
        boolean holding = !payout.isPaid() && (!decisions.givenBack() || payout.isInDoubt());
        Money hold = holding ? payout.amount().negated() : Money.ZERO;
        Money bank = payout.moved().negated();
        Money loss = decisions.writtenOff();

        // Whatever is left is ours to lose, or somebody else's to get back.
        Money risk = customer.plus(hold).plus(bank).plus(loss).negated();

        return EMPTY.with(Account.CUSTOMER, customer)
                .with(Account.HOLD, hold)
                .with(Account.BANK, bank)
                .with(Account.LOSS, loss)
                .with(Account.RISK, risk);
    }

    /** These books with one balance replaced. Used to rebuild the books from stored entries. */
    public Books with(Account account, Money balance) {
        EnumMap<Account, Money> copy = new EnumMap<>(Account.class);
        copy.putAll(balances);
        if (balance.isZero()) {
            copy.remove(account);
        } else {
            copy.put(account, balance);
        }
        return new Books(copy);
    }

    public Money balance(Account account) {
        return balances.getOrDefault(account, Money.ZERO);
    }

    /** The entries that lead from {@code current} to these books. Accounts that stay the same are left out. */
    public Map<Account, Money> changesFrom(Books current) {
        EnumMap<Account, Money> changes = new EnumMap<>(Account.class);
        for (Account account : Account.values()) {
            Money change = balance(account).minus(current.balance(account));
            if (!change.isZero()) {
                changes.put(account, change);
            }
        }
        return Collections.unmodifiableMap(changes);
    }

    /** The part of the bank's risk limit that this payout uses (FR-41). */
    public Money moneyAtRisk() {
        Money risk = balance(Account.RISK);
        return risk.isPositive() ? risk : Money.ZERO;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Books books && balances.equals(books.balances);
    }

    @Override
    public int hashCode() {
        return balances.hashCode();
    }

    @Override
    public String toString() {
        return "Books" + balances;
    }
}
