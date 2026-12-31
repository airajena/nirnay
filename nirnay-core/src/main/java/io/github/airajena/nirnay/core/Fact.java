package io.github.airajena.nirnay.core;

import java.time.LocalDate;

/**
 * One piece of evidence about one attempt. Facts are stored for good and never change.
 *
 * <p>Only evidence that proves something is a fact. A timeout or an early "not found" belongs in the history of an
 * attempt, not here.
 */
public sealed interface Fact {

    /** A message without an amount. */
    enum Signal implements Fact {
        /** The request provably never left us. */
        NOT_SENT(true),
        /** The bank says it paid. */
        SUCCESS(false),
        /** The bank says it did not pay. Another attempt may work. */
        DECLINED(true),
        /** The bank says it did not pay, and another attempt cannot work. */
        REFUSED(true),
        /** The bank has no record, and none can appear any more. See {@link BankProfile#provesNotFound}. */
        NOT_FOUND_FINAL(true),
        /** No file that could list the attempt does. */
        ABSENT(true),
        /** The bank confirmed to a person that it did not pay. */
        CONFIRMED_NOT_PAID(true);

        private final boolean provesNotPaid;

        Signal(boolean provesNotPaid) {
            this.provesNotPaid = provesNotPaid;
        }

        boolean provesNotPaid() {
            return provesNotPaid;
        }
    }

    /** The bank's file lists the payment. */
    record Settled(RowId row, Money amount) implements Fact {
        public Settled {
            requirePositive(amount);
        }
    }

    /** The bank's file lists money that came back. */
    record Returned(RowId row, Money amount) implements Fact {
        public Returned {
            requirePositive(amount);
        }
    }

    /** Where a row stands. Two rows with the same amount are two different facts. */
    record RowId(LocalDate fileDate, int rowNumber) {}

    private static void requirePositive(Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("a file row needs a positive amount, not " + amount);
        }
    }
}
