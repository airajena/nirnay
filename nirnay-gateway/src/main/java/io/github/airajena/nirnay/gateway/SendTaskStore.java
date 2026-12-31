package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message.SendPayment;
import io.github.airajena.nirnay.messaging.Times;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The table {@code send_task}. */
@Repository
class SendTaskStore {

    private final JdbcClient jdbc;

    SendTaskStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Stores a command. A repeated one changes nothing, whatever has become of the first. */
    void add(SendPayment command) {
        jdbc.sql("""
                INSERT INTO send_task (attempt_id, bank_code, bank_reference, amount_paise, beneficiary_token, state,
                                       send_before, refund_deadline)
                VALUES (:attempt, :bank, :reference, :amount, :beneficiary, 'READY', :sendBefore, :deadline)
                ON CONFLICT (attempt_id) DO NOTHING
                """)
                .param("attempt", command.attemptId())
                .param("bank", command.bankCode())
                .param("reference", command.bankReference())
                .param("amount", command.amountPaise())
                .param("beneficiary", command.beneficiaryToken())
                .param("sendBefore", Times.toSql(command.sendBefore()))
                .param("deadline", Times.toSql(command.refundDeadline()))
                .update();
    }

    /**
     * Takes one task for sending. Only one caller ever gets it, and nothing leads back to {@code READY}. That is why an
     * attempt is sent at most once (FR-20).
     */
    Optional<SendTask> claim(String bankCode, Instant now) {
        return jdbc.sql("""
                UPDATE send_task SET state = 'SENDING', claimed_at = :now
                 WHERE attempt_id = (SELECT attempt_id FROM send_task
                                      WHERE bank_code = :bank AND state = 'READY' AND send_before > :now
                                      ORDER BY send_before
                                      LIMIT 1
                                        FOR UPDATE SKIP LOCKED)
                RETURNING attempt_id, bank_code, bank_reference, amount_paise, beneficiary_token, send_before
                """)
                .param("bank", bankCode)
                .param("now", Times.toSql(now))
                .query(SendTaskStore::read)
                .optional();
    }

    void markAnswered(UUID attemptId) {
        jdbc.sql("UPDATE send_task SET state = 'ANSWERED' WHERE attempt_id = :attempt AND state = 'SENDING'")
                .param("attempt", attemptId)
                .update();
    }

    /** Only for the one who claimed the task and knows that the call was not made. */
    void giveUp(UUID attemptId) {
        jdbc.sql("UPDATE send_task SET state = 'EXPIRED' WHERE attempt_id = :attempt AND state = 'SENDING'")
                .param("attempt", attemptId)
                .update();
    }

    /** Closes tasks that nobody claimed in time. From now on nobody can. */
    List<SendTask> expire(Instant now, int limit) {
        return jdbc.sql("""
                UPDATE send_task SET state = 'EXPIRED'
                 WHERE attempt_id IN (SELECT attempt_id FROM send_task
                                       WHERE state = 'READY' AND send_before <= :now
                                       LIMIT :limit
                                         FOR UPDATE SKIP LOCKED)
                RETURNING attempt_id, bank_code, bank_reference, amount_paise, beneficiary_token, send_before
                """)
                .param("now", Times.toSql(now))
                .param("limit", limit)
                .query(SendTaskStore::read)
                .list();
    }

    Optional<UUID> findAttempt(String bankCode, String bankReference) {
        return jdbc.sql("SELECT attempt_id FROM send_task WHERE bank_code = :bank AND bank_reference = :reference")
                .param("bank", bankCode)
                .param("reference", bankReference)
                .query(UUID.class)
                .optional();
    }

    private static SendTask read(ResultSet row, int number) throws SQLException {
        return new SendTask(
                row.getObject("attempt_id", UUID.class),
                row.getString("bank_code"),
                row.getString("bank_reference"),
                row.getLong("amount_paise"),
                row.getString("beneficiary_token"),
                Times.read(row, "send_before"));
    }
}
