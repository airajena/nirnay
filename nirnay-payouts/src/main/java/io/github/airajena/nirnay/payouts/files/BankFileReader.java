package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.core.Money;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads the format of docs/05 §3, line by line, so that the size of a file does not matter.
 *
 * <p>It is strict on purpose. "This payment is not in the file" leads to a second payment, so a file that is even a
 * little strange must not be believed (FR-30).
 */
final class BankFileReader {

    /** One line about money. */
    record Row(int number, String reference, boolean debit, Money amount, Instant bankTime) {}

    /** What the last line says, and what we counted. */
    record Totals(int rows, Money debits, Money credits) {}

    private static final int LONGEST_LINE = 256;
    private static final Pattern REFERENCE = Pattern.compile("[!-{}~]{1,64}");
    /** Without a sign and without leading zeros, so that there is only one way to write an amount. */
    private static final Pattern NUMBER = Pattern.compile("0|[1-9]\\d{0,17}");

    private final BufferedReader text;
    private final StringBuilder line = new StringBuilder();
    private int lineNumber;

    private BankFileReader(InputStream content) {
        // A new decoder reports broken characters instead of replacing them.
        this.text = new BufferedReader(new InputStreamReader(content, StandardCharsets.UTF_8.newDecoder()));
    }

    /**
     * Reads a whole file.
     *
     * @param onRow gets every row, but only the return of this method means that they can be trusted
     */
    static Totals read(InputStream content, String bankCode, LocalDate date, Consumer<Row> onRow)
            throws IOException, BadFileException {
        try {
            return new BankFileReader(content).read(bankCode, date, onRow);
        } catch (CharacterCodingException e) {
            throw new BadFileException("not valid UTF-8");
        } catch (ArithmeticException e) {
            throw new BadFileException("the amounts are too large to add up");
        }
    }

    private Totals read(String bankCode, LocalDate date, Consumer<Row> onRow) throws IOException, BadFileException {
        String header = "H|1|" + bankCode + "|" + date;
        if (!header.equals(nextLine())) {
            throw bad("expected the header " + header);
        }
        int rows = 0;
        Money debits = Money.ZERO;
        Money credits = Money.ZERO;
        while (true) {
            String next = nextLine();
            if (next == null) {
                throw bad("the last line is missing");
            }
            String[] fields = next.split("\\|", -1);
            if (fields[0].equals("T")) {
                Totals counted = new Totals(rows, debits, credits);
                checkEnd(fields, counted);
                return counted;
            }
            Row row = row(fields, rows + 1);
            rows++;
            if (row.debit()) {
                debits = debits.plus(row.amount());
            } else {
                credits = credits.plus(row.amount());
            }
            onRow.accept(row);
        }
    }

    private Row row(String[] fields, int expectedNumber) throws BadFileException {
        if (fields.length != 6 || !fields[0].equals("R")) {
            throw bad("not a row");
        }
        if (number(fields[1]) != expectedNumber) {
            throw bad("expected row number " + expectedNumber);
        }
        if (!REFERENCE.matcher(fields[2]).matches()) {
            throw bad("broken reference");
        }
        boolean debit = fields[3].equals("DEBIT");
        if (!debit && !fields[3].equals("CREDIT")) {
            throw bad("neither DEBIT nor CREDIT");
        }
        Money amount = Money.ofPaise(number(fields[4]));
        if (!amount.isPositive()) {
            throw bad("an amount has to be positive");
        }
        try {
            return new Row(
                    expectedNumber,
                    fields[2],
                    debit,
                    amount,
                    OffsetDateTime.parse(fields[5]).toInstant());
        } catch (DateTimeException e) {
            throw bad("broken time");
        }
    }

    private void checkEnd(String[] fields, Totals counted) throws IOException, BadFileException {
        if (fields.length != 4
                || number(fields[1]) != counted.rows()
                || number(fields[2]) != counted.debits().paise()
                || number(fields[3]) != counted.credits().paise()) {
            throw bad("the last line does not fit to the rows");
        }
        if (nextLine() != null) {
            throw bad("something follows after the last line");
        }
    }

    private long number(String text) throws BadFileException {
        if (!NUMBER.matcher(text).matches()) {
            throw bad("not a number");
        }
        return Long.parseLong(text);
    }

    /** Like {@link BufferedReader#readLine()}, but with a limit, and only complete lines count. */
    private @Nullable String nextLine() throws IOException, BadFileException {
        lineNumber++;
        line.setLength(0);
        for (int next = text.read(); next != '\n'; next = text.read()) {
            if (next == -1) {
                if (line.isEmpty()) {
                    return null;
                }
                throw bad("the line has no end");
            }
            if (line.length() == LONGEST_LINE) {
                throw bad("the line is too long");
            }
            line.append((char) next);
        }
        return line.toString();
    }

    /** Never quotes the content, because this ends up in a log. */
    private BadFileException bad(String reason) {
        return new BadFileException("line " + lineNumber + ": " + reason);
    }
}
