package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Times;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** How a bank is doing, known to all copies of the gateway through the table {@code bank_state} (FR-26). */
@Component
class BankHealth {

    enum State {
        WORKING,
        /** It has just refused several calls in a row, or it is back after an outage. Payments need a permit too. */
        WEAK,
        /** Only single probes go out. */
        DOWN
    }

    private static final Logger LOG = LoggerFactory.getLogger(BankHealth.class);

    /** A bank with too many calls refuses some of them in a row, and a moment later it works. That is not an outage. */
    private static final Duration SHORTEST_OUTAGE = Duration.ofSeconds(1);

    private final JdbcClient jdbc;
    private final GatewaySettings settings;

    BankHealth(JdbcClient jdbc, GatewaySettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    State stateOf(String bankCode, Instant now) {
        return jdbc.sql("""
                        SELECT CASE WHEN down_since IS NOT NULL THEN 'DOWN'
                                    WHEN failed_in_row >= :limit OR back_at > :recently THEN 'WEAK'
                                    ELSE 'WORKING' END
                          FROM bank_state WHERE bank_code = :bank
                        """)
                .param("limit", settings.failuresUntilDown())
                .param("recently", Times.toSql(now.minus(settings.slowReturn())))
                .param("bank", bankCode)
                .query((row, _) -> State.valueOf(row.getString(1)))
                .optional()
                .orElse(State.WORKING);
    }

    /** Whether the caller may send the next probe. Of all copies, one gets a yes. */
    boolean takeProbe(String bankCode, Instant now) {
        return jdbc.sql("""
                        UPDATE bank_state SET next_probe_at = :next
                         WHERE bank_code = :bank AND next_probe_at <= :now
                        """)
                        .param("next", Times.toSql(now.plus(settings.probeEvery())))
                        .param("bank", bankCode)
                        .param("now", Times.toSql(now))
                        .update()
                == 1;
    }

    /** The bank gave a usable answer, whatever it said. */
    void answered(String bankCode, Instant now) {
        // Changes no row in good times, so calls do not wait for each other here.
        jdbc.sql("""
                UPDATE bank_state
                   SET failed_in_row = 0, failing_since = NULL, down_since = NULL, next_probe_at = NULL,
                       back_at = CASE WHEN down_since IS NULL THEN back_at ELSE :now END
                 WHERE bank_code = :bank AND failed_in_row > 0
                """).param("now", Times.toSql(now)).param("bank", bankCode).update();
    }

    void failed(String bankCode, Instant now) {
        jdbc.sql("""
                INSERT INTO bank_state (bank_code, failed_in_row, failing_since) VALUES (:bank, 1, :now)
                ON CONFLICT (bank_code) DO UPDATE
                   SET failed_in_row = bank_state.failed_in_row + 1,
                       failing_since = coalesce(bank_state.failing_since, excluded.failing_since)
                """).param("bank", bankCode).param("now", Times.toSql(now)).update();
        int wentDown = jdbc.sql("""
                UPDATE bank_state SET down_since = :now, next_probe_at = :next
                 WHERE bank_code = :bank AND down_since IS NULL
                   AND failed_in_row >= :limit AND failing_since <= :longEnough
                """)
                .param("now", Times.toSql(now))
                .param("next", Times.toSql(now.plus(settings.probeEvery())))
                .param("bank", bankCode)
                .param("limit", settings.failuresUntilDown())
                .param("longEnough", Times.toSql(now.minus(SHORTEST_OUTAGE)))
                .update();
        if (wentDown > 0) {
            LOG.warn("{} counts as down", bankCode);
        }
    }
}
