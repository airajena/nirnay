package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.Times;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables {@code fact} and {@code decision}. Rows are added and never changed. */
@Repository
class EvidenceStore {

    private final JdbcClient jdbc;

    EvidenceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns false if we have this message already. */
    boolean insertIfNew(StoredFact fact) {
        Money amount = fact.amount();
        return jdbc.sql("""
                        INSERT INTO fact (attempt_id, kind, amount_paise, source, source_key, asked_at, bank_time,
                                          recorded_by, received_at)
                        VALUES (:attempt, :kind, :amount, :source, :sourceKey, :askedAt, :bankTime, :recordedBy,
                                :receivedAt)
                        ON CONFLICT (attempt_id, source, source_key) DO NOTHING
                        """)
                        .param("attempt", fact.attemptId())
                        .param("kind", fact.kind().name())
                        .param("amount", amount == null ? null : amount.paise(), Types.BIGINT)
                        .param("source", fact.source().name())
                        .param("sourceKey", fact.sourceKey())
                        .param("askedAt", Times.toSqlOrNull(fact.askedAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                        .param("bankTime", Times.toSqlOrNull(fact.bankTime()), Types.TIMESTAMP_WITH_TIMEZONE)
                        .param("recordedBy", fact.recordedBy(), Types.VARCHAR)
                        .param("receivedAt", Times.toSql(fact.receivedAt()))
                        .update()
                == 1;
    }

    /** All facts about all attempts of a payout, history included. */
    List<StoredFact> factsOf(UUID payoutId) {
        return jdbc.sql("""
                SELECT f.* FROM fact f JOIN attempt a ON a.id = f.attempt_id
                 WHERE a.payout_id = :payout
                 ORDER BY f.id
                """)
                .param("payout", payoutId)
                .query(EvidenceStore::fact)
                .list();
    }

    /** When we learned that an attempt was never sent. Empty if it was, or if we do not know. */
    Optional<Instant> notSentAt(UUID attemptId) {
        return jdbc.sql("SELECT min(received_at) AS at FROM fact WHERE attempt_id = :attempt AND kind = 'NOT_SENT'")
                .param("attempt", attemptId)
                .query((row, _) -> Optional.ofNullable(timeOrNull(row, "at")))
                .single();
    }

    /** Returns false if this decision was made already. */
    boolean insertIfNew(StoredDecision decision) {
        return jdbc.sql("""
                        INSERT INTO decision (payout_id, kind, amount_paise, request_key, decided_by, note, decided_at)
                        VALUES (:payout, :kind, :amount, :key, :by, :note, :at)
                        ON CONFLICT (payout_id, request_key) DO NOTHING
                        """)
                        .param("payout", decision.payoutId())
                        .param("kind", decision.kind().name())
                        .param("amount", decision.amount().paise())
                        .param("key", decision.requestKey())
                        .param("by", decision.decidedBy())
                        .param("note", decision.note(), Types.VARCHAR)
                        .param("at", Times.toSql(decision.decidedAt()))
                        .update()
                == 1;
    }

    List<StoredDecision> decisionsOf(UUID payoutId) {
        return jdbc.sql("SELECT * FROM decision WHERE payout_id = :payout ORDER BY id")
                .param("payout", payoutId)
                .query(EvidenceStore::decision)
                .list();
    }

    private static StoredFact fact(ResultSet row, int number) throws SQLException {
        Long paise = row.getObject("amount_paise", Long.class);
        return new StoredFact(
                row.getObject("attempt_id", UUID.class),
                FactKind.valueOf(row.getString("kind")),
                paise == null ? null : Money.ofPaise(paise),
                StoredFact.Source.valueOf(row.getString("source")),
                row.getString("source_key"),
                timeOrNull(row, "asked_at"),
                timeOrNull(row, "bank_time"),
                row.getString("recorded_by"),
                Times.read(row, "received_at"));
    }

    private static StoredDecision decision(ResultSet row, int number) throws SQLException {
        return new StoredDecision(
                row.getObject("payout_id", UUID.class),
                StoredDecision.Kind.valueOf(row.getString("kind")),
                Money.ofPaise(row.getLong("amount_paise")),
                row.getString("request_key"),
                row.getString("decided_by"),
                row.getString("note"),
                Times.read(row, "decided_at"));
    }

    private static @Nullable Instant timeOrNull(ResultSet row, String column) throws SQLException {
        OffsetDateTime time = row.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }
}
