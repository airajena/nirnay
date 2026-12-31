package io.github.airajena.nirnay.core;

/**
 * An amount in whole paise. It can be negative, because the books need debits and credits.
 *
 * <p>Arithmetic fails on overflow instead of wrapping around.
 */
public record Money(long paise) implements Comparable<Money> {

    public static final Money ZERO = new Money(0);

    public static Money ofPaise(long paise) {
        return paise == 0 ? ZERO : new Money(paise);
    }

    public Money plus(Money other) {
        return ofPaise(Math.addExact(paise, other.paise));
    }

    public Money minus(Money other) {
        return ofPaise(Math.subtractExact(paise, other.paise));
    }

    public Money negated() {
        return ofPaise(Math.negateExact(paise));
    }

    public boolean isZero() {
        return paise == 0;
    }

    public boolean isPositive() {
        return paise > 0;
    }

    public boolean isNegative() {
        return paise < 0;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(paise, other.paise);
    }

    /** For people and logs: {@code ₹4000.00}. */
    @Override
    public String toString() {
        long rupees = Math.abs(paise / 100);
        long rest = Math.abs(paise % 100);
        return (paise < 0 ? "-₹" : "₹") + rupees + (rest < 10 ? ".0" : ".") + rest;
    }
}
