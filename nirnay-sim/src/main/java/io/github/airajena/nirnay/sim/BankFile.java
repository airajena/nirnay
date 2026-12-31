package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * A daily file of a bank.
 *
 * @param statedRows the number of rows according to the last line of the file
 */
record BankFile(LocalDate date, List<Row> rows, int statedRows) {

    /** A payment ({@code debit}) or money that came back. */
    record Row(int number, Reference reference, boolean debit, Money amount) {}

    BankFile {
        rows = List.copyOf(rows);
    }

    boolean isComplete() {
        return rows.size() == statedRows;
    }
}
