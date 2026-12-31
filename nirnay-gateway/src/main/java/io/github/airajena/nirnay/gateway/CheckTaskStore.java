package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Times;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The table {@code check_task}: which attempts to ask about, and how often we did. */
@Repository
class CheckTaskStore {

    /** @param number which check of this attempt it is, from 1 */
    record Check(UUID attemptId, String bankCode, String bankReference, int number) {}

    private final JdbcClient jdbc;
    private final List<Duration> checksAfter;

    CheckTaskStore(JdbcClient jdbc, GatewaySettings settings) {
        this.jdbc = jdbc;
        this.checksAfter = settings.checksAfter();
    }

    /** Has to be called in the transaction that claims the attempt, so that a crash afterwards is noticed. */
    void plan(UUID attemptId, Instant now) {
        if (checksAfter.isEmpty()) {
            return;
        }
        jdbc.sql("""
                INSERT INTO check_task (attempt_id, bank_code, next_at, deadline)
                SELECT attempt_id, bank_code, :next, refund_deadline FROM send_task WHERE attempt_id = :attempt
                ON CONFLICT (attempt_id) DO NOTHING
                """)
                .param("attempt", attemptId)
                .param("next", Times.toSql(now.plus(checksAfter.getFirst())))
                .update();
    }

    /**
     * Takes the next due check, most checks left first, then the closest deadline. The check counts from now on, even
     * if we die before asking (FR-25).
     */
    Optional<Check> claim(String bankCode, Instant now) {
        return claim(bankCode, now, checksAfter.size());
    }

    /** Takes a check for finding out whether a bank is back. Never the last one of an attempt, because it may fail. */
    Optional<Check> claimProbe(String bankCode, Instant now) {
        return claim(bankCode, now, checksAfter.size() - 1);
    }

    boolean hasProbe(String bankCode, Instant now) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM check_task
                                        WHERE bank_code = :bank AND stopped_at IS NULL AND next_at <= :now
                                          AND used < :last)
                        """)
                .param("bank", bankCode)
                .param("now", Times.toSql(now))
                .param("last", checksAfter.size() - 1)
                .query(Boolean.class)
                .single();
    }

    /** For a check that provably did not reach the bank, so it does not count. */
    void giveBack(Check check, Instant nextAt) {
        jdbc.sql("""
                UPDATE check_task SET used = used - 1, next_at = :next
                 WHERE attempt_id = :attempt AND used = :number
                """)
                .param("next", Times.toSql(nextAt))
                .param("attempt", check.attemptId())
                .param("number", check.number())
                .update();
    }

    private Optional<Check> claim(String bankCode, Instant now, int usedBelow) {
        return jdbc.sql("""
                UPDATE check_task SET used = check_task.used + 1,
                       next_at = :now + (:pauses::INTERVAL[])[check_task.used + 1]
                  FROM send_task
                 WHERE check_task.attempt_id = (SELECT attempt_id FROM check_task
                                                 WHERE bank_code = :bank AND stopped_at IS NULL AND next_at <= :now
                                                   AND used < :usedBelow
                                                 ORDER BY used, deadline
                                                 LIMIT 1
                                                   FOR UPDATE SKIP LOCKED)
                   AND send_task.attempt_id = check_task.attempt_id
                RETURNING check_task.attempt_id, check_task.bank_code, send_task.bank_reference, check_task.used
                """)
                .param("bank", bankCode)
                .param("now", Times.toSql(now))
                .param("usedBelow", usedBelow)
                .param("pauses", pauses())
                .query((row, _) -> new Check(
                        row.getObject("attempt_id", UUID.class),
                        row.getString("bank_code"),
                        row.getString("bank_reference"),
                        row.getInt("used")))
                .optional();
    }

    /** Remembers the wish even if the command to send has not arrived yet. */
    void stop(UUID attemptId, Instant now) {
        jdbc.sql("""
                INSERT INTO check_task (attempt_id, stopped_at) VALUES (:attempt, :now)
                ON CONFLICT (attempt_id) DO UPDATE SET stopped_at = excluded.stopped_at
                 WHERE check_task.stopped_at IS NULL
                """).param("attempt", attemptId).param("now", Times.toSql(now)).update();
    }

    /**
     * The pause after each check, as an array of PostgreSQL. After the last one there is none, so {@code next_at}
     * becomes empty. Counting from the real check keeps the distance even if we were away for hours.
     */
    private String pauses() {
        StringBuilder pauses = new StringBuilder("{");
        for (int i = 1; i < checksAfter.size(); i++) {
            pauses.append(i == 1 ? "" : ",")
                    .append(checksAfter.get(i).minus(checksAfter.get(i - 1)).toMillis())
                    .append(" ms");
        }
        return pauses.append("}").toString();
    }
}
