package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.BankProfile.FileRange;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.messaging.Times;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables {@code payout} and {@code attempt}. */
@Repository
class PayoutStore {

    private final JdbcClient jdbc;

    PayoutStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Returns false if this client has used the key before. If a request with the same key is running at this moment,
     * the statement waits for it to end.
     */
    boolean insertIfNew(StoredPayout payout) {
        return jdbc.sql("""
                        INSERT INTO payout (id, client_id, idempotency_key, request_hash, account_id, bank_code,
                                            amount_paise, beneficiary_token, status, provisional, refund_deadline,
                                            created_at)
                        VALUES (:id, :client, :key, :hash, :account, :bank, :amount, :beneficiary, :status,
                                :provisional, :deadline, :createdAt)
                        ON CONFLICT (client_id, idempotency_key) DO NOTHING
                        """)
                        .param("id", payout.id())
                        .param("client", payout.clientId())
                        .param("key", payout.idempotencyKey())
                        .param("hash", payout.requestHash().bytes())
                        .param("account", payout.accountId())
                        .param("bank", payout.bankCode())
                        .param("amount", payout.amount().paise())
                        .param("beneficiary", payout.beneficiaryToken())
                        .param("status", payout.status().name())
                        .param("provisional", payout.provisional())
                        .param("deadline", Times.toSql(payout.refundDeadline()))
                        .param("createdAt", Times.toSql(payout.createdAt()))
                        .update()
                == 1;
    }

    /**
     * Locks the payout until the end of the transaction. This has to be the first step of every change: under READ
     * COMMITTED, all later statements then see everything that was committed for this payout before (ADR-009).
     */
    StoredPayout lock(UUID id) {
        return jdbc.sql("SELECT * FROM payout WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(PayoutStore::payout)
                .single();
    }

    Optional<StoredPayout> find(UUID id) {
        return jdbc.sql("SELECT * FROM payout WHERE id = :id")
                .param("id", id)
                .query(PayoutStore::payout)
                .optional();
    }

    StoredPayout findByKey(String clientId, String idempotencyKey) {
        return jdbc.sql("SELECT * FROM payout WHERE client_id = :client AND idempotency_key = :key")
                .param("client", clientId)
                .param("key", idempotencyKey)
                .query(PayoutStore::payout)
                .single();
    }

    void updateStatus(UUID id, Status status, boolean provisional) {
        jdbc.sql("UPDATE payout SET status = :status, provisional = :provisional WHERE id = :id")
                .param("status", status.name())
                .param("provisional", provisional)
                .param("id", id)
                .update();
    }

    void insertAttempt(StoredAttempt attempt) {
        jdbc.sql("""
                INSERT INTO attempt (id, payout_id, number, bank_code, profile_version, bank_reference, send_before,
                                     listed_from, listed_until, created_at)
                VALUES (:id, :payout, :number, :bank, :profile, :reference, :sendBefore, :from, :until, :createdAt)
                """)
                .param("id", attempt.id())
                .param("payout", attempt.payoutId())
                .param("number", attempt.number())
                .param("bank", attempt.bankCode())
                .param("profile", attempt.profileVersion())
                .param("reference", attempt.bankReference())
                .param("sendBefore", Times.toSql(attempt.sendBefore()))
                .param("from", attempt.listedIn().from())
                .param("until", attempt.listedIn().until())
                .param("createdAt", Times.toSql(attempt.createdAt()))
                .update();
    }

    List<StoredAttempt> attemptsOf(UUID payoutId) {
        return jdbc.sql("SELECT * FROM attempt WHERE payout_id = :payout ORDER BY number")
                .param("payout", payoutId)
                .query(PayoutStore::attempt)
                .list();
    }

    Optional<StoredAttempt> findAttempt(UUID id) {
        return jdbc.sql("SELECT * FROM attempt WHERE id = :id")
                .param("id", id)
                .query(PayoutStore::attempt)
                .optional();
    }

    private static StoredPayout payout(ResultSet row, int number) throws SQLException {
        return new StoredPayout(
                row.getObject("id", UUID.class),
                row.getString("client_id"),
                row.getString("idempotency_key"),
                RequestHash.stored(row.getBytes("request_hash")),
                row.getObject("account_id", UUID.class),
                row.getString("bank_code"),
                Money.ofPaise(row.getLong("amount_paise")),
                row.getString("beneficiary_token"),
                Status.valueOf(row.getString("status")),
                row.getBoolean("provisional"),
                Times.read(row, "refund_deadline"),
                Times.read(row, "created_at"));
    }

    private static StoredAttempt attempt(ResultSet row, int number) throws SQLException {
        return new StoredAttempt(
                row.getObject("id", UUID.class),
                row.getObject("payout_id", UUID.class),
                row.getInt("number"),
                row.getString("bank_code"),
                row.getInt("profile_version"),
                row.getString("bank_reference"),
                Times.read(row, "send_before"),
                new FileRange(
                        row.getObject("listed_from", LocalDate.class), row.getObject("listed_until", LocalDate.class)),
                Times.read(row, "created_at"));
    }
}
