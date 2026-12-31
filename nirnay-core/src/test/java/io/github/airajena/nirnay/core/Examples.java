package io.github.airajena.nirnay.core;

import io.github.airajena.nirnay.core.Fact.Returned;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Fact.Settled;
import java.time.LocalDate;

/** Short names for test data. The usual payout is ₹4,000, as in the design. */
final class Examples {

    static final Money AMOUNT = Money.ofPaise(400_000);
    static final Money ONE_RUPEE = Money.ofPaise(100);

    private static final LocalDate DAY = LocalDate.of(2027, 1, 10);

    private Examples() {}

    static Fact settled(int row, Money amount) {
        return new Settled(new RowId(DAY, row), amount);
    }

    static Fact returned(int row, Money amount) {
        return new Returned(new RowId(DAY, row), amount);
    }
}
