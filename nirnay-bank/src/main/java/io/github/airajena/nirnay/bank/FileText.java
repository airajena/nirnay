package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.sim.bank.SimulatedBank;
import io.github.airajena.nirnay.sim.bank.SimulatedBank.Row;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Writes daily files in the format of docs/05 §3. */
final class FileText {

    private FileText() {}

    static String complete(String bankCode, LocalDate day, List<Row<String>> rows) {
        return cutOff(bankCode, day, rows, rows.size()) + "T|" + rows.size() + "|" + sum(rows, true) + "|"
                + sum(rows, false) + "\n";
    }

    /** Without the last line, and perhaps without some rows. */
    static String cutOff(String bankCode, LocalDate day, List<Row<String>> rows, int firstRows) {
        StringBuilder text = new StringBuilder("H|1|" + bankCode + "|" + day + "\n");
        rows.stream().limit(firstRows).forEach(row -> text.append(line(row)));
        return text.toString();
    }

    private static String line(Row<String> row) {
        String time = row.bookedAt()
                .truncatedTo(ChronoUnit.SECONDS)
                .atZone(SimulatedBank.ZONE)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        return "R|" + row.number() + "|" + row.reference() + "|" + (row.debit() ? "DEBIT" : "CREDIT") + "|"
                + row.amount().paise() + "|" + time + "\n";
    }

    private static long sum(List<Row<String>> rows, boolean debits) {
        return rows.stream()
                .filter(row -> row.debit() == debits)
                .mapToLong(row -> row.amount().paise())
                .sum();
    }
}
