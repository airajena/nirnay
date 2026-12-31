package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.ReviewReason;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.ReviewCase.Subject;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables {@code review_case} and {@code case_resolution}. */
@Repository
class CaseStore {

    /** The open money comes from the ledger, so it cannot differ from the books. */
    private static final String SELECT = """
            SELECT c.*, r.bank_reference,
                   (SELECT coalesce(sum(e.delta_paise), 0)::BIGINT FROM ledger_entry e
                     WHERE (e.payout_id = c.payout_id AND e.account = 'RISK')
                        OR (e.bank_code = c.bank_code AND e.file_date = c.file_date AND e.row_number = c.row_number
                            AND e.account = 'UNEXPLAINED')) AS open_paise
              FROM review_case c
              LEFT JOIN bank_file_row r USING (bank_code, file_date, row_number)
            """;

    private final JdbcClient jdbc;

    CaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Opens, changes or closes the case of a payout, so that it says exactly this (FR-42). */
    void setReasons(StoredPayout payout, Set<ReviewReason> reasons, Instant now) {
        if (reasons.isEmpty()) {
            jdbc.sql("UPDATE review_case SET closed_at = :now WHERE payout_id = :payout AND closed_at IS NULL")
                    .param("now", Times.toSql(now))
                    .param("payout", payout.id())
                    .update();
            return;
        }
        jdbc.sql("""
                INSERT INTO review_case (payout_id, bank_code, reasons, opened_at)
                VALUES (:payout, :bank, :reasons, :now)
                ON CONFLICT (payout_id) WHERE closed_at IS NULL
                DO UPDATE SET reasons = excluded.reasons WHERE review_case.reasons <> excluded.reasons
                """)
                .param("payout", payout.id())
                .param("bank", payout.bankCode())
                .param("reasons", reasons.stream().sorted().map(Enum::name).toArray(String[]::new))
                .param("now", Times.toSql(now))
                .update();
    }

    void openForRow(String bankCode, RowId row, Instant now) {
        jdbc.sql("""
                INSERT INTO review_case (bank_code, file_date, row_number, reasons, opened_at)
                VALUES (:bank, :date, :number, :reasons, :now)
                """)
                .param("bank", bankCode)
                .param("date", row.fileDate())
                .param("number", row.rowNumber())
                .param("reasons", new String[] {ReviewCase.UNEXPLAINED_ROW})
                .param("now", Times.toSql(now))
                .update();
    }

    void close(long id, Instant now) {
        jdbc.sql("UPDATE review_case SET closed_at = :now WHERE id = :id")
                .param("now", Times.toSql(now))
                .param("id", id)
                .update();
    }

    /** Two people who act on the same case wait for each other here. */
    void lock(long id) {
        jdbc.sql("SELECT id FROM review_case WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(Long.class)
                .single();
    }

    Optional<ReviewCase> find(long id) {
        return jdbc.sql(SELECT + " WHERE c.id = :id")
                .param("id", id)
                .query(CaseStore::reviewCase)
                .optional();
    }

    Optional<ReviewCase> findOpen(UUID payoutId) {
        return jdbc.sql(SELECT + " WHERE c.payout_id = :payout AND c.closed_at IS NULL")
                .param("payout", payoutId)
                .query(CaseStore::reviewCase)
                .optional();
    }

    /** The oldest first. */
    List<ReviewCase> list(boolean open, long afterId, int limit) {
        return jdbc.sql(SELECT + " WHERE c.id > :after AND c.closed_at IS " + (open ? "NULL" : "NOT NULL")
                        + " ORDER BY c.id LIMIT :limit")
                .param("after", afterId)
                .param("limit", limit)
                .query(CaseStore::reviewCase)
                .list();
    }

    void insert(StoredResolution resolution) {
        Money amount = resolution.amount();
        jdbc.sql("""
                INSERT INTO case_resolution (case_id, request_key, request_hash, action, amount_paise, note,
                                             resolved_by, resolved_at)
                VALUES (:case, :key, :hash, :action, :amount, :note, :by, :at)
                """)
                .param("case", resolution.caseId())
                .param("key", resolution.requestKey())
                .param("hash", resolution.requestHash().bytes())
                .param("action", resolution.action().name())
                .param("amount", amount == null ? null : amount.paise(), Types.BIGINT)
                .param("note", resolution.note(), Types.VARCHAR)
                .param("by", resolution.resolvedBy())
                .param("at", Times.toSql(resolution.resolvedAt()))
                .update();
    }

    List<StoredResolution> resolutionsOf(long caseId) {
        return jdbc.sql("SELECT * FROM case_resolution WHERE case_id = :case ORDER BY resolved_at, request_key")
                .param("case", caseId)
                .query(CaseStore::resolution)
                .list();
    }

    private static ReviewCase reviewCase(ResultSet row, int number) throws SQLException {
        OffsetDateTime closedAt = row.getObject("closed_at", OffsetDateTime.class);
        return new ReviewCase(
                row.getLong("id"),
                subject(row),
                List.of((String[]) row.getArray("reasons").getArray()),
                Money.ofPaise(row.getLong("open_paise")),
                Times.read(row, "opened_at"),
                closedAt == null ? null : closedAt.toInstant());
    }

    private static Subject subject(ResultSet row) throws SQLException {
        UUID payout = row.getObject("payout_id", UUID.class);
        String bank = row.getString("bank_code");
        return payout != null
                ? new Subject.OfPayout(payout, bank)
                : new Subject.OfRow(
                        bank,
                        new RowId(row.getObject("file_date", LocalDate.class), row.getInt("row_number")),
                        row.getString("bank_reference"));
    }

    private static StoredResolution resolution(ResultSet row, int number) throws SQLException {
        Long paise = row.getObject("amount_paise", Long.class);
        return new StoredResolution(
                row.getLong("case_id"),
                row.getString("request_key"),
                RequestHash.stored(row.getBytes("request_hash")),
                StoredResolution.Action.valueOf(row.getString("action")),
                paise == null ? null : Money.ofPaise(paise),
                row.getString("note"),
                row.getString("resolved_by"),
                Times.read(row, "resolved_at"));
    }
}
