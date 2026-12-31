package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.sim.bank.SimulatedBank.Row;
import java.time.LocalDate;
import java.util.List;

/**
 * A daily file of a bank.
 *
 * @param statedRows the number of rows according to the last line of the file
 */
record BankFile(LocalDate date, List<Row<Reference>> rows, int statedRows) {

    BankFile {
        rows = List.copyOf(rows);
    }

    boolean isComplete() {
        return rows.size() == statedRows;
    }
}
