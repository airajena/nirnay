package io.github.airajena.nirnay.payouts;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.SqlGauges;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.test.context.TestPropertySource;

/** The numbers that alerts are made of. A bank of its own, because the other tests share theirs. */
@TestPropertySource(properties = "management.prometheus.metrics.export.enabled=true")
class PayoutMetricsTest extends ServiceTest {

    private final String bank = "METRICS_" + UUID.randomUUID();

    @Autowired
    private PayoutMetrics metrics;

    @Autowired
    private MeterRegistry registry;

    @LocalManagementPort
    private int managementPort;

    @Test
    void showsMoneyInDoubtAndItsAge() {
        Client client = newClient(Money.ofPaise(1_000_000));
        addBank(bank);
        setRiskLimit(bank, Money.ofPaise(700));
        StoredPayout payout = accepted(client.order("k1", AMOUNT, bank));
        accepted(client.order("k2", Money.ofPaise(100), bank));
        owner.sql("UPDATE payout SET created_at = ? WHERE id = ?")
                .params(OffsetDateTime.ofInstant(Instant.now().minusSeconds(3_600), ZoneOffset.UTC), payout.id())
                .update();

        metrics.measure();

        assertThat(gauge("nirnay.in.doubt.paise")).isEqualTo(400_100);
        assertThat(gauge("nirnay.oldest.in.doubt.seconds")).isBetween(3_600.0, 3_700.0);
        assertThat(gauge("nirnay.risk.limit.paise")).isEqualTo(700);
        assertThat(gauge("nirnay.risk.used.paise")).isZero();
    }

    /** The names here are the ones in deploy/monitoring/alerts.yaml. */
    @Test
    void prometheusCanReadThemOnTheirOwnPort() throws Exception {
        addBank(bank);
        metrics.measure();

        try (HttpClient http = HttpClient.newHttpClient()) {
            String page = http.send(
                            HttpRequest.newBuilder(
                                            URI.create("http://127.0.0.1:" + managementPort + "/actuator/prometheus"))
                                    .build(),
                            BodyHandlers.ofString())
                    .body();
            assertThat(page)
                    .contains(
                            "nirnay_oldest_in_doubt_seconds{",
                            "nirnay_risk_used_paise{",
                            "nirnay_oldest_case_seconds ",
                            "nirnay_outbox_oldest_seconds ",
                            "nirnay_clock_difference_seconds ",
                            "nirnay_measured_timestamp_seconds ",
                            "nirnay_dead_messages_total{topic=\"nirnay.bank-facts\"} 0.0");
        }
    }

    @Test
    void aValueThatIsGoneDisappears() {
        MeterRegistry own = new SimpleMeterRegistry();
        SqlGauges gauges = new SqlGauges(owner, own);

        gauges.measure("cases", "", "SELECT 'A' AS reason, 3 AS value", Map.of());
        assertThat(own.get("cases").tag("reason", "A").gauge().value()).isEqualTo(3);

        gauges.measure("cases", "", "SELECT 'B' AS reason, 1 AS value", Map.of());
        assertThat(own.find("cases").tag("reason", "A").gauge()).isNull();
        assertThat(own.get("cases").tag("reason", "B").gauge().value()).isEqualTo(1);
    }

    private double gauge(String name) {
        return registry.get(name).tag("bank", bank).gauge().value();
    }
}
