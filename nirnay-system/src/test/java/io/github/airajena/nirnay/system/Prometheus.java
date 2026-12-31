package io.github.airajena.nirnay.system;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import tools.jackson.databind.JsonNode;

/** A real Prometheus with our real alert rules. Only their waiting times are short: an hour is a tenth of a second. */
final class Prometheus implements AutoCloseable {

    private static final Pattern NAME = Pattern.compile("- alert: (\\w+)");
    private static final int PORT = 9090;

    private final String rules;
    private final GenericContainer<?> container;
    private final Http http;

    Prometheus(Path alerts, HttpClient client, List<Copy> payouts, List<Copy> gateways) {
        try {
            rules = Files.readString(alerts);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String quickRules = rules.replaceAll("for: \\w+", "for: 0s")
                .replaceAll("(\\d+) \\* 3600", "$1 * 0.1")
                .replaceAll("(\\d+) \\* 60\\b", "$1 * 1");
        payouts.forEach(copy -> Testcontainers.exposeHostPorts(copy.healthPort()));
        gateways.forEach(copy -> Testcontainers.exposeHostPorts(copy.healthPort()));
        String settings = """
                global: { scrape_interval: 1s, scrape_timeout: 1s, evaluation_interval: 1s }
                rule_files: [/etc/prometheus/alerts.yaml]
                scrape_configs:
                  - job_name: payouts
                    metrics_path: /actuator/prometheus
                    static_configs: [{ targets: [%s] }]
                  - job_name: gateway
                    metrics_path: /actuator/prometheus
                    static_configs: [{ targets: [%s] }]
                """.formatted(targets(payouts), targets(gateways));
        container = new GenericContainer<>("prom/prometheus:v3.17.0")
                .withExposedPorts(PORT)
                .withCopyToContainer(Transferable.of(settings), "/etc/prometheus/prometheus.yml")
                .withCopyToContainer(Transferable.of(quickRules), "/etc/prometheus/alerts.yaml")
                .waitingFor(Wait.forHttp("/-/ready").forPort(PORT));
        container.start();
        http = new Http(client, container.getMappedPort(PORT));
    }

    private static String targets(List<Copy> copies) {
        return copies.stream()
                .map(copy -> "'host.testcontainers.internal:" + copy.healthPort() + "'")
                .collect(Collectors.joining(", "));
    }

    /** Every alert that we have. */
    Set<String> known() {
        return NAME.matcher(rules)
                .results()
                .map(match -> match.group(1))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    Set<String> firing() {
        Set<String> names = new TreeSet<>();
        for (JsonNode alert : http.sure("GET", "/api/v1/alerts", "").get("data").get("alerts")) {
            if (alert.get("state").stringValue().equals("firing")) {
                names.add(alert.get("labels").get("alertname").stringValue());
            }
        }
        return names;
    }

    /** How many copies answer. */
    long reachable() {
        return http.sure("GET", "/api/v1/targets?state=active", "")
                .get("data")
                .get("activeTargets")
                .valueStream()
                .filter(target -> target.get("health").stringValue().equals("up"))
                .count();
    }

    @Override
    public void close() {
        container.stop();
    }
}
