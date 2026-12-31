package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.Ids;
import io.github.airajena.nirnay.messaging.Times;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables {@code bank_file} and {@code bank_file_row}, and what files mean for attempts. */
@Repository
class BankFileStore {

    record FileId(String bankCode, LocalDate date) {}

    /** One line of all files of all banks. */
    record RowKey(String bankCode, RowId id) {

        /** Comes before every real one. */
        static final RowKey FIRST = new RowKey("", new RowId(LocalDate.EPOCH, 1));
    }

    /** @param attemptId empty if we do not know the reference */
    record LoadedRow(RowKey key, boolean debit, Money amount, Optional<UUID> attemptId) {}

    private final JdbcClient jdbc;
    private final JdbcTemplate batches;

    BankFileStore(JdbcClient jdbc, JdbcTemplate batches) {
        this.jdbc = jdbc;
        this.batches = batches;
    }

    /**
     * The files we still need, and those that the bank may have replaced since we loaded them.
     *
     * @param newest the youngest day to ask for
     * @param checkedBefore look again at files that we have not looked at since then
     * @param loadedAfter but only if they were loaded after this
     */
    List<FileId> toFetch(LocalDate newest, Instant checkedBefore, Instant loadedAfter) {
        return jdbc.sql("""
                SELECT b.bank_code, day::DATE AS day
                  FROM bank_risk b
                 CROSS JOIN LATERAL (SELECT min(listed_from) AS first FROM attempt WHERE bank_code = b.bank_code) a
                 CROSS JOIN LATERAL generate_series(a.first, :newest::DATE, INTERVAL '1 day') AS day
                  LEFT JOIN bank_file f ON f.bank_code = b.bank_code AND f.file_date = day::DATE
                 WHERE f.file_date IS NULL OR (f.checked_at < :checkedBefore AND f.loaded_at > :loadedAfter)
                 ORDER BY day, b.bank_code
                """)
                .param("newest", newest)
                .param("checkedBefore", Times.toSql(checkedBefore))
                .param("loadedAfter", Times.toSql(loadedAfter))
                .query((row, _) -> new FileId(row.getString("bank_code"), row.getObject("day", LocalDate.class)))
                .list();
    }

    Optional<byte[]> hashOf(FileId file) {
        return jdbc.sql("SELECT sha256 FROM bank_file WHERE bank_code = :bank AND file_date = :date")
                .param("bank", file.bankCode())
                .param("date", file.date())
                .query((row, _) -> row.getBytes("sha256"))
                .optional();
    }

    void markChecked(FileId file, Instant now) {
        jdbc.sql("UPDATE bank_file SET checked_at = :now WHERE bank_code = :bank AND file_date = :date")
                .param("now", Times.toSql(now))
                .param("bank", file.bankCode())
                .param("date", file.date())
                .update();
    }

    /** Returns false if another copy of the service was faster. */
    boolean insertIfNew(FileId file, byte[] hash, BankFileReader.Totals totals, Instant now) {
        return jdbc.sql("""
                        INSERT INTO bank_file (bank_code, file_date, sha256, row_count, debits_paise, credits_paise,
                                               loaded_at, checked_at)
                        VALUES (:bank, :date, :hash, :rows, :debits, :credits, :now, :now)
                        ON CONFLICT (bank_code, file_date) DO NOTHING
                        """)
                        .param("bank", file.bankCode())
                        .param("date", file.date())
                        .param("hash", hash)
                        .param("rows", totals.rows())
                        .param("debits", totals.debits().paise())
                        .param("credits", totals.credits().paise())
                        .param("now", Times.toSql(now))
                        .update()
                == 1;
    }

    void insertRows(FileId file, List<BankFileReader.Row> rows) {
        batches.batchUpdate(
                """
                INSERT INTO bank_file_row (bank_code, file_date, row_number, bank_reference, direction, amount_paise,
                                           bank_time)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                rows.stream()
                        .map(row -> new Object[] {
                            file.bankCode(),
                            file.date(),
                            row.number(),
                            row.reference(),
                            row.debit() ? "DEBIT" : "CREDIT",
                            row.amount().paise(),
                            Times.toSql(row.bankTime())
                        })
                        .toList());
    }

    /** The next rows that nobody has applied yet, in a fixed order. */
    List<RowKey> findUnapplied(RowKey after, int limit) {
        return jdbc.sql("""
                SELECT bank_code, file_date, row_number FROM bank_file_row
                 WHERE applied_at IS NULL AND (bank_code, file_date, row_number) > (:bank, :date, :number)
                 ORDER BY bank_code, file_date, row_number
                 LIMIT :limit
                """)
                .param("bank", after.bankCode())
                .param("date", after.id().fileDate())
                .param("number", after.id().rowNumber())
                .param("limit", limit)
                .query((row, _) -> new RowKey(
                        row.getString("bank_code"),
                        new RowId(row.getObject("file_date", LocalDate.class), row.getInt("row_number"))))
                .list();
    }

    /** Empty if the row was applied in the meantime, or if somebody else is working on it. */
    Optional<LoadedRow> lockUnapplied(RowKey key) {
        return jdbc.sql("""
                SELECT r.direction, r.amount_paise, a.id AS attempt_id
                  FROM bank_file_row r
                  LEFT JOIN attempt a ON a.bank_code = r.bank_code AND a.bank_reference = r.bank_reference
                 WHERE r.bank_code = :bank AND r.file_date = :date AND r.row_number = :number
                   AND r.applied_at IS NULL
                   FOR UPDATE OF r SKIP LOCKED
                """)
                .param("bank", key.bankCode())
                .param("date", key.id().fileDate())
                .param("number", key.id().rowNumber())
                .query((row, _) -> new LoadedRow(
                        key,
                        row.getString("direction").equals("DEBIT"),
                        Money.ofPaise(row.getLong("amount_paise")),
                        Optional.ofNullable(row.getObject("attempt_id", UUID.class))))
                .optional();
    }

    void markApplied(RowKey row, Instant now) {
        jdbc.sql("""
                UPDATE bank_file_row SET applied_at = :now
                 WHERE bank_code = :bank AND file_date = :date AND row_number = :number
                """)
                .param("now", Times.toSql(now))
                .param("bank", row.bankCode())
                .param("date", row.id().fileDate())
                .param("number", row.id().rowNumber())
                .update();
    }

    void markProvenByFile(UUID attemptId, Instant now) {
        jdbc.sql("UPDATE attempt SET file_proof_at = :now WHERE id = :id AND file_proof_at IS NULL")
                .param("now", Times.toSql(now))
                .param("id", attemptId)
                .update();
    }

    /** Money moved, and nobody knows why. Our books follow the bank anyway (G2). */
    void postUnexplained(LoadedRow row, Instant now) {
        Money bank = row.debit() ? row.amount().negated() : row.amount();
        UUID posting = Ids.next(now);
        insertEntry(posting, row, "BANK", bank, now);
        insertEntry(posting, row, "UNEXPLAINED", bank.negated(), now);
    }

    private void insertEntry(UUID posting, LoadedRow row, String account, Money change, Instant now) {
        jdbc.sql("""
                INSERT INTO ledger_entry (posting_id, bank_code, file_date, row_number, account, delta_paise, created_at)
                VALUES (:posting, :bank, :date, :number, :account, :delta, :now)
                """)
                .param("posting", posting)
                .param("bank", row.key().bankCode())
                .param("date", row.key().id().fileDate())
                .param("number", row.key().id().rowNumber())
                .param("account", account)
                .param("delta", change.paise())
                .param("now", Times.toSql(now))
                .update();
    }

    /**
     * Attempts that no file lists although every file that could list them is loaded (FR-31). One statement sees one
     * moment of the database, so a file is either completely visible to it or not at all.
     */
    List<UUID> findAbsent(int limit) {
        return jdbc.sql("""
                SELECT a.id
                  FROM attempt a
                 WHERE a.file_proof_at IS NULL
                   AND (SELECT count(*) FROM bank_file f
                         WHERE f.bank_code = a.bank_code
                           AND f.file_date BETWEEN a.listed_from AND a.listed_until)
                       = a.listed_until - a.listed_from + 1
                   AND NOT EXISTS (SELECT 1 FROM bank_file_row r
                                    WHERE r.bank_code = a.bank_code
                                      AND r.bank_reference = a.bank_reference)
                 LIMIT :limit
                """).param("limit", limit).query(UUID.class).list();
    }
}
