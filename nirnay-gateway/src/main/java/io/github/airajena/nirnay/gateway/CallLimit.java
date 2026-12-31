package io.github.airajena.nirnay.gateway;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * How many calls all copies together may make per bank and second (FR-27, ADR-011). Status checks always need a permit,
 * payments only while a bank is weak.
 *
 * <p>The limit follows the bank. It starts low, grows after every second that used it up, and is cut in half after a
 * second in which more than one in ten calls failed. The clock is the one of the database, so copies with different
 * clocks agree on the second.
 */
@Component
class CallLimit {

    enum Kind {
        SEND,
        CHECK
    }

    /** Payments have no highest value, because we do not know what the bank can handle. */
    private static final int NO_HIGHEST = 1_000_000;

    private final JdbcClient jdbc;
    private final int mostChecks;

    CallLimit(JdbcClient jdbc, GatewaySettings settings) {
        this.jdbc = jdbc;
        this.mostChecks = settings.checksPerSecond();
    }

    /** Has to be called before the call, so that a crash can waste a permit but never exceed the limit. */
    boolean takePermit(String bankCode, Kind kind) {
        return count(bankCode, kind, 1, 0);
    }

    /** Counts in the second in which we notice, which can be later than the one of the call. */
    void failed(String bankCode, Kind kind) {
        count(bankCode, kind, 0, 1);
    }

    /** Returns false if the current second has no room. */
    private boolean count(String bankCode, Kind kind, int used, int failed) {
        // Checks can wait, so they grow by one. Payments expire, so they grow by a quarter.
        int growth = kind == Kind.CHECK ? 1_000 : 4;
        return jdbc.sql("""
                        INSERT INTO call_window AS this (bank_code, kind, second_start, allowed, used, failed)
                        SELECT :bank, :kind, clock.second, coalesce(
                                   (SELECT CASE WHEN last.failed * 10 > last.used THEN greatest(1, last.allowed / 2)
                                                WHEN last.used < last.allowed THEN last.allowed
                                                ELSE least(:most, last.allowed + 1 + last.allowed / :growth) END
                                      FROM call_window last
                                     WHERE last.bank_code = :bank AND last.kind = :kind
                                       AND last.second_start < clock.second
                                       AND last.second_start >= clock.second - INTERVAL '10 s'
                                     ORDER BY last.second_start DESC
                                     LIMIT 1),
                                   :start), :used, :failed
                          FROM (SELECT date_trunc('second', clock_timestamp()) AS second) clock
                        ON CONFLICT (bank_code, kind, second_start) DO UPDATE
                           SET used = this.used + excluded.used, failed = this.failed + excluded.failed
                         WHERE this.used + excluded.used <= this.allowed
                        """)
                        .param("bank", bankCode)
                        .param("kind", kind.name())
                        .param("most", kind == Kind.CHECK ? mostChecks : NO_HIGHEST)
                        .param("growth", growth)
                        .param("start", Math.max(1, mostChecks / 4))
                        .param("used", used)
                        .param("failed", failed)
                        .update()
                == 1;
    }

    @Scheduled(fixedDelayString = "1h")
    void deleteOld() {
        jdbc.sql("DELETE FROM call_window WHERE second_start < clock_timestamp() - INTERVAL '1 h'")
                .update();
    }
}
