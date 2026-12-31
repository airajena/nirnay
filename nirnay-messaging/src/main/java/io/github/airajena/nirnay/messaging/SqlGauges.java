package io.github.airajena.nirnay.messaging;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Metrics whose values are read from the database. All copies of a service report the same number, so a query has to take
 * the highest and not the sum.
 */
public class SqlGauges {

    private static final String VALUE = "value";

    private final JdbcClient jdbc;
    private final MeterRegistry registry;
    private final Map<String, MultiGauge> gauges = new HashMap<>();

    public SqlGauges(JdbcClient jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.registry = registry;
    }

    /**
     * Reads the gauge again. Every column except {@code value} becomes a label.
     *
     * @param name with dots, such as {@code nirnay.risk.used.paise}
     */
    public synchronized void measure(String name, String description, String sql, Map<String, ?> parameters) {
        List<MultiGauge.Row<Number>> rows = new ArrayList<>();
        for (Map<String, Object> row : jdbc.sql(sql).params(parameters).query().listOfRows()) {
            Tags labels = Tags.empty();
            for (Map.Entry<String, Object> column : row.entrySet()) {
                if (!column.getKey().equals(VALUE)) {
                    labels = labels.and(column.getKey(), String.valueOf(column.getValue()));
                }
            }
            rows.add(MultiGauge.Row.of(labels, (Number) Objects.requireNonNull(row.get(VALUE), name)));
        }
        gauges.computeIfAbsent(
                        name,
                        _ -> MultiGauge.builder(name).description(description).register(registry))
                .register(rows, true);
    }
}
