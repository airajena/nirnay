package io.github.airajena.nirnay.payouts.files;

import io.github.airajena.nirnay.messaging.SqlGauges;
import io.github.airajena.nirnay.messaging.Times;
import io.github.airajena.nirnay.payouts.PayoutRules;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Whether the banks' files arrive, and whether we can use them. */
@Component
class FileMetrics {

    enum Rejection {
        /** Cut off, or against the agreed format. */
        BROKEN,
        /** Not the file that we loaded for the same day. */
        DIFFERENT
    }

    private final SqlGauges gauges;
    private final MeterRegistry registry;
    private final FileSettings settings;
    private final PayoutRules rules;
    private final Clock clock;

    FileMetrics(JdbcClient jdbc, MeterRegistry registry, FileSettings settings, PayoutRules rules, Clock clock) {
        this.gauges = new SqlGauges(jdbc, registry);
        this.registry = registry;
        this.settings = settings;
        this.rules = rules;
        this.clock = clock;
    }

    Counter rejected(String bankCode, Rejection reason) {
        return registry.counter(
                "nirnay.files.rejected",
                "bank",
                bankCode,
                "reason",
                reason.name().toLowerCase(Locale.ROOT));
    }

    @Scheduled(fixedDelayString = "${nirnay.metrics.every:15s}")
    void measure() {
        Instant now = Times.now(clock);
        gauges.measure(
                "nirnay.file.late.seconds",
                "Time since the end of the oldest day without a file",
                """
                SELECT b.bank_code AS bank,
                       greatest(0, coalesce(extract(EPOCH FROM :now
                           - (min(missing.day) + INTERVAL '1 day') AT TIME ZONE :zone), 0)) AS value
                  FROM bank_risk b
                  LEFT JOIN LATERAL (
                       SELECT day
                         FROM generate_series((SELECT min(listed_from) FROM attempt WHERE bank_code = b.bank_code),
                                              :newest::DATE, INTERVAL '1 day') AS day
                        WHERE NOT EXISTS (SELECT 1 FROM bank_file f
                                           WHERE f.bank_code = b.bank_code AND f.file_date = day::DATE)) missing
                       ON TRUE
                 GROUP BY b.bank_code
                """,
                Map.of(
                        "now",
                        Times.toSql(now),
                        "zone",
                        rules.bankZone().getId(),
                        "newest",
                        LocalDate.ofInstant(now, rules.bankZone()).minusDays(settings.newestAgeDays())));
        gauges.measure("nirnay.unexplained.paise", "Money in file rows that belong to no payout", """
                SELECT b.bank_code AS bank, coalesce(sum(r.amount_paise), 0) AS value
                  FROM bank_risk b
                  LEFT JOIN review_case c
                         ON c.bank_code = b.bank_code AND c.closed_at IS NULL AND c.row_number IS NOT NULL
                  LEFT JOIN bank_file_row r
                         ON (r.bank_code, r.file_date, r.row_number) = (c.bank_code, c.file_date, c.row_number)
                 GROUP BY b.bank_code
                """, Map.of());
    }
}
