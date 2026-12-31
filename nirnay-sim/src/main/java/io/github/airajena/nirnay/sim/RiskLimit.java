package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;

/** The money at risk that all payouts at one bank may use together (design §10). */
final class RiskLimit {

    private final Money limit;
    private Money used = Money.ZERO;

    RiskLimit(Money limit) {
        this.limit = limit;
    }

    static RiskLimit unlimited() {
        return new RiskLimit(Money.ofPaise(Long.MAX_VALUE));
    }

    boolean hasRoomFor(Money amount) {
        return amount.compareTo(limit.minus(used)) <= 0;
    }

    /** Follows the books. Losses can exceed the limit, because they are facts and not decisions. */
    void move(Money change) {
        used = used.plus(change);
    }

    Money used() {
        return used;
    }

    Money limit() {
        return limit;
    }
}
