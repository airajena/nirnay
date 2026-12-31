package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.SqlGauges;
import io.github.airajena.nirnay.messaging.Times;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** How the banks are doing, and who pretends to be one (docs/11 §1). */
@Component
class GatewayMetrics {

    private final SqlGauges gauges;
    private final MeterRegistry registry;
    private final GatewaySettings settings;
    private final Clock clock;

    GatewayMetrics(JdbcClient jdbc, MeterRegistry registry, GatewaySettings settings, Clock clock) {
        this.gauges = new SqlGauges(jdbc, registry);
        this.registry = registry;
        this.settings = settings;
        this.clock = clock;
        // A counter that first appears with 1 looks as if it had never grown.
        settings.callbackSecrets().keySet().forEach(this::forgedCallbacks);
        forgedCallbacks("unknown");
    }

    /** @param bankCode as named by the caller. Only our banks get a label, so nobody can create thousands of them */
    Counter forgedCallbacks(String bankCode) {
        String bank = settings.callbackSecrets().containsKey(bankCode) ? bankCode : "unknown";
        return registry.counter("nirnay.callbacks.forged", "bank", bank);
    }

    @Scheduled(fixedDelayString = "${nirnay.metrics.every:15s}")
    void measure() {
        String[] banks = settings.callbackSecrets().keySet().toArray(String[]::new);
        gauges.measure("nirnay.bank.down", "1 while the bank counts as down", """
                SELECT bank, (EXISTS (SELECT 1 FROM bank_state
                                       WHERE bank_code = bank AND down_since IS NOT NULL))::INT AS value
                  FROM unnest(:banks::TEXT[]) AS bank
                """, Map.of("banks", banks));
        gauges.measure(
                "nirnay.checks.waiting",
                "Status checks that are due, but have no permit yet",
                """
                SELECT bank, (SELECT count(*) FROM check_task
                               WHERE bank_code = bank AND stopped_at IS NULL AND next_at <= :now AND deadline > :now)
                             AS value
                  FROM unnest(:banks::TEXT[]) AS bank
                """,
                Map.of("banks", banks, "now", Times.toSql(Times.now(clock))));
    }
}
