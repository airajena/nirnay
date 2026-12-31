package io.github.airajena.nirnay.payouts.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.files.BankFileReader.Row;
import io.github.airajena.nirnay.payouts.files.BankFileReader.Totals;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BankFileReaderTest {

    private static final LocalDate DAY = LocalDate.of(2027, 1, 10);

    /** The example of docs/05 §3. */
    private static final String EXAMPLE = """
            H|1|BANK_C|2027-01-10
            R|1|nir-0198f3a2-1|DEBIT|400000|2027-01-10T10:00:03+05:30
            R|2|nir-0198f3a2-1|CREDIT|400000|2027-01-10T18:40:00+05:30
            R|3|FEE-2027-01|DEBIT|1500|2027-01-10T23:00:00+05:30
            T|3|401500|400000
            """;

    @Test
    void readsTheExample() throws Exception {
        List<Row> rows = new ArrayList<>();

        Totals totals = read(EXAMPLE, rows);

        assertThat(totals).isEqualTo(new Totals(3, Money.ofPaise(401_500), Money.ofPaise(400_000)));
        assertThat(rows)
                .containsExactly(
                        new Row(1, "nir-0198f3a2-1", true, Money.ofPaise(400_000), at("2027-01-10T04:30:03Z")),
                        new Row(2, "nir-0198f3a2-1", false, Money.ofPaise(400_000), at("2027-01-10T13:10:00Z")),
                        new Row(3, "FEE-2027-01", true, Money.ofPaise(1_500), at("2027-01-10T17:30:00Z")));
    }

    /** Nothing happened that day, and the file says so. That is different from no file. */
    @Test
    void anEmptyDayIsAValidFile() throws Exception {
        assertThat(read("H|1|BANK_C|2027-01-10\nT|0|0|0\n", new ArrayList<>()))
                .isEqualTo(new Totals(0, Money.ZERO, Money.ZERO));
    }

    /** F2: wherever the connection breaks, we notice it. */
    @Test
    void refusesEveryFileThatWasCutOff() {
        byte[] whole = EXAMPLE.getBytes(StandardCharsets.UTF_8);

        for (int length = 0; length < whole.length; length++) {
            assertRefused(Arrays.copyOf(whole, length));
        }
    }

    @Test
    void refusesEveryFileWithAMissingOrRepeatedLine() {
        List<String> lines = EXAMPLE.lines().toList();

        for (int i = 0; i < lines.size(); i++) {
            List<String> missing = new ArrayList<>(lines);
            missing.remove(i);
            assertRefused(missing);
            List<String> repeated = new ArrayList<>(lines);
            repeated.add(i, lines.get(i));
            assertRefused(repeated);
        }
    }

    /** Whatever single character gets lost or changed on the way, no amount and no row count may slip through. */
    @Test
    void refusesEveryChangedDigitOfAnAmount() {
        for (int i = 0; i < EXAMPLE.length(); i++) {
            boolean inAmount = EXAMPLE.substring(0, i).matches("(?s).*(DEBIT|CREDIT|T\\|3|T\\|3\\|401500)\\|\\d*")
                    && Character.isDigit(EXAMPLE.charAt(i));
            if (inAmount) {
                char other = EXAMPLE.charAt(i) == '9' ? '8' : (char) (EXAMPLE.charAt(i) + 1);
                assertRefused(
                        (EXAMPLE.substring(0, i) + other + EXAMPLE.substring(i + 1)).getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    /** A "~" stands for the end of a line. */
    @ParameterizedTest
    @CsvSource(
            quoteCharacter = '"',
            value = {
                "H|1|BANK_C, H|1|BANK_D, line 1: expected the header H|1|BANK_C|2027-01-10",
                "H|1|, H|2|, line 1: expected the header H|1|BANK_C|2027-01-10",
                "2027-01-10~R|1, 2027-01-11~R|1, line 1: expected the header H|1|BANK_C|2027-01-10",
                "R|2|, R|3|, line 3: expected row number 2",
                "R|2|, X|2|, line 3: not a row",
                "|DEBIT|1500|, |DEBIT|1500|x|, line 4: not a row",
                "|DEBIT|1500|, |debit|1500|, line 4: neither DEBIT nor CREDIT",
                "|DEBIT|1500|, |DEBIT|0|, line 4: an amount has to be positive",
                "|DEBIT|1500|, |DEBIT|-1500|, line 4: not a number",
                "|DEBIT|1500|, |DEBIT|+1500|, line 4: not a number",
                "|DEBIT|1500|, |DEBIT|15.00|, line 4: not a number",
                "|DEBIT|1500|, |DEBIT|01500|, line 4: not a number",
                "|DEBIT|1500|, |DEBIT|9999999999999999999|, line 4: not a number",
                "FEE-2027-01, \"\", line 4: broken reference",
                "FEE-2027-01, a b, line 4: broken reference",
                "23:00:00, 25:00:00, line 4: broken time",
                "23:00:00+05:30, 23:00:00, line 4: broken time",
                "T|3|401500, T|4|401500, line 5: the last line does not fit to the rows",
                "T|3|401500|400000, T|3|400000|401500, line 5: the last line does not fit to the rows",
                "T|3|401500|400000, T|3|401500, line 5: the last line does not fit to the rows",
                "T|3|401500|400000, T|3|401500|400000~R|4|x|DEBIT|1|2027-01-10T10:00:03Z, "
                        + "line 6: something follows after the last line"
            })
    void saysWhatIsWrong(String part, String replacement, String reason) {
        String broken = EXAMPLE.replace(part.replace('~', '\n'), replacement.replace('~', '\n'));
        assertThat(broken).isNotEqualTo(EXAMPLE);

        assertThatExceptionOfType(BadFileException.class)
                .isThrownBy(() -> read(broken, new ArrayList<>()))
                .withMessage(reason);
    }

    @Test
    void refusesWhatWouldFillTheMemory() {
        assertThatExceptionOfType(BadFileException.class)
                .isThrownBy(() -> read("H".repeat(1_000_000), new ArrayList<>()))
                .withMessage("line 1: the line is too long");
    }

    @Test
    void refusesBrokenCharactersAndHugeSums() {
        byte[] broken = EXAMPLE.getBytes(StandardCharsets.UTF_8);
        broken[30] = (byte) 0xFF;
        assertRefused(broken);

        String huge = "999999999999999999";
        StringBuilder text = new StringBuilder("H|1|BANK_C|2027-01-10\n");
        for (int i = 1; i <= 10; i++) {
            text.append("R|%d|x|DEBIT|%s|2027-01-10T10:00:03Z\n".formatted(i, huge));
        }
        assertRefused(text.append("T|10|0|0\n").toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void assertRefused(List<String> lines) {
        assertRefused((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static void assertRefused(byte[] content) {
        assertThatExceptionOfType(BadFileException.class)
                .as(new String(content, StandardCharsets.UTF_8))
                .isThrownBy(() -> BankFileReader.read(new ByteArrayInputStream(content), "BANK_C", DAY, _ -> {}));
    }

    private static Totals read(String text, List<Row> rows) throws IOException, BadFileException {
        return BankFileReader.read(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), "BANK_C", DAY, rows::add);
    }

    private static Instant at(String time) {
        return Instant.parse(time);
    }
}
