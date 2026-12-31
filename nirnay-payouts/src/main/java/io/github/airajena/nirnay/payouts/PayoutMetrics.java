package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.messaging.SqlGauges;
import io.github.airajena.nirnay.messaging.Times;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** What the business has to watch (docs/11 §1). Labels never name a payout or a customer. */
@Component
class PayoutMetrics {

    private final SqlGauges gauges;
    private final MeterRegistry registry;
    private final Clock clock;

    PayoutMetrics(JdbcClient jdbc, MeterRegistry registry, Clock clock) {
        this.gauges = new SqlGauges(jdbc, registry);
        this.registry = registry;
        this.clock = clock;
    }

    /** Counts a new status, but only if the transaction really ends well. */
    void statusChanged(String bankCode, Status status) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                registry.counter("nirnay.payouts", "bank", bankCode, "status", status.name())
                        .increment();
            }
        });
    }

    @Scheduled(fixedDelayString = "${nirnay.metrics.every:15s}")
    void measure() {
        Map<String, ?> now = Map.of("now", Times.toSql(Times.now(clock)));
        gauges.measure("nirnay.in.doubt.paise", "Money of payouts without an outcome", """
                SELECT b.bank_code AS bank, coalesce(sum(p.amount_paise), 0) AS value
                  FROM bank_risk b
                  LEFT JOIN payout p ON p.bank_code = b.bank_code AND p.status IN ('PROCESSING', 'IN_REVIEW')
                 GROUP BY b.bank_code
                """, Map.of());
        gauges.measure("nirnay.oldest.in.doubt.seconds", "Age of the oldest payout without an outcome", """
                SELECT b.bank_code AS bank, coalesce(extract(EPOCH FROM :now - min(p.created_at)), 0) AS value
                  FROM bank_risk b
                  LEFT JOIN payout p ON p.bank_code = b.bank_code AND p.status IN ('PROCESSING', 'IN_REVIEW')
                 GROUP BY b.bank_code
                """, now);
        gauges.measure("nirnay.risk.used.paise", "Our own money that may be lost", """
                SELECT bank_code AS bank, used_paise AS value FROM bank_risk
                """, Map.of());
        gauges.measure("nirnay.risk.limit.paise", "Refunds in doubt stop here", """
                SELECT bank_code AS bank, limit_paise AS value FROM bank_risk
                """, Map.of());
        gauges.measure("nirnay.review.cases.open", "Cases that wait for a person", """
                SELECT reason, count(*) AS value FROM review_case, unnest(reasons) AS reason
                 WHERE closed_at IS NULL GROUP BY reason
                """, Map.of());
        gauges.measure("nirnay.oldest.case.seconds", "Age of the oldest open case", """
                SELECT coalesce(extract(EPOCH FROM :now - min(opened_at)), 0) AS value
                  FROM review_case WHERE closed_at IS NULL
                """, now);
    }
}
