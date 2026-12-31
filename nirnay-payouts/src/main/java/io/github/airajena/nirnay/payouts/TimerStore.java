package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.messaging.Times;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The table {@code timer}. A timer only says when to evaluate a payout again. What to do then is up to the rules. */
@Repository
class TimerStore {

    record Timer(long id, UUID payoutId) {}

    private final JdbcClient jdbc;

    TimerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void planRetry(UUID payoutId, Instant dueAt) {
        plan(payoutId, "RETRY", dueAt);
    }

    void planRefundDeadline(UUID payoutId, Instant dueAt) {
        plan(payoutId, "REFUND_DEADLINE", dueAt);
    }

    /**
     * Locks the next due timer together with its payout. It never waits: a payout that is busy right now is left for
     * the next round. Waiting here while holding the timer could end in a deadlock with a fact that plans a new one.
     */
    Optional<Timer> lockNextDue(Instant now) {
        return jdbc.sql("""
                SELECT timer.id, timer.payout_id
                  FROM timer JOIN payout ON payout.id = timer.payout_id
                 WHERE timer.done_at IS NULL AND timer.due_at <= :now
                 ORDER BY timer.due_at
                 LIMIT 1
                   FOR UPDATE OF timer, payout SKIP LOCKED
                """)
                .param("now", Times.toSql(now))
                .query((row, _) -> new Timer(row.getLong("id"), row.getObject("payout_id", UUID.class)))
                .optional();
    }

    void markDone(long id, Instant now) {
        jdbc.sql("UPDATE timer SET done_at = :now WHERE id = :id")
                .param("now", Times.toSql(now))
                .param("id", id)
                .update();
    }

    void postpone(long id, Instant dueAt) {
        jdbc.sql("UPDATE timer SET due_at = :due WHERE id = :id AND done_at IS NULL")
                .param("due", Times.toSql(dueAt))
                .param("id", id)
                .update();
    }

    int deleteDoneBefore(Instant time) {
        return jdbc.sql("DELETE FROM timer WHERE done_at < :time")
                .param("time", Times.toSql(time))
                .update();
    }

    private void plan(UUID payoutId, String kind, Instant dueAt) {
        jdbc.sql("""
                INSERT INTO timer (payout_id, kind, due_at) VALUES (:payout, :kind, :due)
                ON CONFLICT (payout_id, kind) WHERE done_at IS NULL DO NOTHING
                """)
                .param("payout", payoutId)
                .param("kind", kind)
                .param("due", Times.toSql(dueAt))
                .update();
    }
}
