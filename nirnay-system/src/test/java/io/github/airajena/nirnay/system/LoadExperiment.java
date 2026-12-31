package io.github.airajena.nirnay.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * E5 of docs/09: how many payouts per second one copy of each service accepts, and which part gives up first.
 *
 * <p>Requests leave on a fixed schedule and are timed from the moment they should have left. So a stall counts for
 * everybody who had to wait, and not only for the one request that was on its way.
 */
@Tag("load")
class LoadExperiment {

    private static final Duration PAUSE = Duration.ofSeconds(2);
    private static final Duration WARM_UP = Duration.ofSeconds(15);
    private static final Duration STEP = Duration.ofSeconds(Long.getLong("nirnay.load.seconds", 15));
    private static final int WARM_UP_RATE = 300;
    /** Far above the 100 ms that we want, so that one slow moment does not end the search. */
    private static final double HOPELESS_P99_MILLIS = 500;

    /** @param millis time of every answered request, sorted */
    private record Result(List<Double> millis, int failed) {

        double percentile(double share) {
            return millis.isEmpty() ? Double.NaN : millis.get((int) Math.ceil(share * millis.size()) - 1);
        }
    }

    /** What a service has used since it started. */
    private record Usage(double processorSeconds, double waitedSeconds, double connections) {

        Usage since(Usage before) {
            return new Usage(
                    processorSeconds - before.processorSeconds,
                    waitedSeconds - before.waitedSeconds,
                    connections - before.connections);
        }
    }

    private static final OperatingSystemMXBean MACHINE =
            ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);

    private final AtomicInteger number = new AtomicInteger();

    @Test
    void manyCustomers() throws InterruptedException {
        findTheLimit("200 customers", 200, new int[] {200, 400, 600, 800, 1_000, 1_300});
    }

    /** A company that pays everything from one account. All its payouts wait for the same row. */
    @Test
    void oneCustomer() throws InterruptedException {
        findTheLimit("One customer", 1, new int[] {100, 200, 400, 600});
    }

    private void findTheLimit(String title, int accounts, int[] rates) throws InterruptedException {
        Path logs = Path.of(System.getProperty("nirnay.logs"), "load-" + accounts);
        try (RunningSystem system = new RunningSystem(1, logs, RunningSystem.Purpose.LOAD)) {
            system.start();
            RunningSystem.BANKS.forEach(bank -> system.makeReliable(bank, 0));
            List<Customers.Customer> customers = register(system.payoutsDatabase, accounts);
            send(system, customers, WARM_UP_RATE, WARM_UP);
            System.out.printf("%s%n", title);
            System.out.println(
                    "| Payouts per second | p50 | p99 | Slowest | Failed | Sent to the bank after, p99 | Not sent | Wait for a connection, mean |"
                            + " Processors: payouts | gateway | everything |");
            System.out.println("|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
            for (int rate : rates) {
                waitUntilEverythingIsSent(system);
                Instant start = Instant.now();
                long startNanos = System.nanoTime();
                Usage payoutsBefore = usage(system.payouts.getFirst());
                Usage gatewayBefore = usage(system.gateways.getFirst());
                var _ = MACHINE.getCpuLoad();
                Result result = send(system, customers, rate, STEP);
                double machine = MACHINE.getCpuLoad() * MACHINE.getAvailableProcessors();
                double seconds = (System.nanoTime() - startNanos) / 1e9;
                Usage payouts = usage(system.payouts.getFirst()).since(payoutsBefore);
                Usage gateway = usage(system.gateways.getFirst()).since(gatewayBefore);
                waitUntilEverythingIsSent(system);
                System.out.printf(
                        "| %d | %.0f ms | %.0f ms | %.0f ms | %d | %s | %.1f ms | %.1f | %.1f | %.1f |%n",
                        rate,
                        result.percentile(0.5),
                        result.percentile(0.99),
                        result.percentile(1),
                        result.failed(),
                        sending(system, start),
                        payouts.waitedSeconds() / payouts.connections() * 1_000,
                        payouts.processorSeconds() / seconds,
                        gateway.processorSeconds() / seconds,
                        machine);
                if (result.percentile(0.99) > HOPELESS_P99_MILLIS || result.failed() > 0) {
                    break;
                }
            }
            assertThat(system.payoutsDatabase
                            .sql("SELECT count(*) FROM (SELECT 1 FROM ledger_entry GROUP BY posting_id"
                                    + " HAVING sum(delta_paise) <> 0) AS wrong")
                            .query(Long.class)
                            .single())
                    .isZero();
        }
    }

    /** So that one step does not pay for the one before. */
    private static void waitUntilEverythingIsSent(RunningSystem system) throws InterruptedException {
        await().atMost(Duration.ofMinutes(2))
                .until(() -> isNone(system.payoutsDatabase, "outbox WHERE published_at IS NULL")
                        && isNone(system.gatewayDatabase, "send_task WHERE state IN ('READY', 'SENDING')")
                        && isNone(system.gatewayDatabase, "outbox WHERE published_at IS NULL"));
        // Messages that have just been published still have to be read.
        Thread.sleep(PAUSE);
    }

    private static boolean isNone(JdbcClient database, String rows) {
        return !database.sql("SELECT EXISTS (SELECT 1 FROM " + rows + ")")
                .query(Boolean.class)
                .single();
    }

    private Result send(RunningSystem system, List<Customers.Customer> customers, int rate, Duration duration)
            throws InterruptedException {
        SplittableRandom random = new SplittableRandom(rate);
        ConcurrentLinkedQueue<Double> millis = new ConcurrentLinkedQueue<>();
        AtomicInteger failed = new AtomicInteger();
        int requests = (int) (rate * duration.toMillis() / 1_000);
        long start = System.nanoTime();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                long planned = start + i * 1_000_000_000L / rate;
                long wait = planned - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(Duration.ofNanos(wait));
                }
                var order = new Customers.Order(
                        customers.get(random.nextInt(customers.size())),
                        "load-" + number.incrementAndGet(),
                        RunningSystem.BANKS.get(i % RunningSystem.BANKS.size()),
                        random.nextLong(100, 1_000_000),
                        Duration.ZERO,
                        false);
                threads.execute(() -> {
                    if (isAccepted(system, order)) {
                        millis.add((System.nanoTime() - planned) / 1e6);
                    } else {
                        failed.incrementAndGet();
                    }
                });
            }
        }
        return new Result(millis.stream().sorted().toList(), failed.get());
    }

    private static Usage usage(Copy service) {
        String metrics = service.metrics();
        return new Usage(
                sum(metrics, "process_cpu_time_ns_total") / 1e9,
                sum(metrics, "hikaricp_connections_acquire_seconds_sum"),
                sum(metrics, "hikaricp_connections_acquire_seconds_count"));
    }

    private static double sum(String metrics, String name) {
        List<String> lines = metrics.lines()
                .filter(line -> line.startsWith(name + "{") || line.startsWith(name + " "))
                .toList();
        assertThat(lines).as(name).isNotEmpty();
        return lines.stream()
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .sum();
    }

    private static boolean isAccepted(RunningSystem system, Customers.Order order) {
        try {
            return system.api
                            .call(
                                    "POST",
                                    "/v1/payouts",
                                    Map.of(
                                            "Authorization",
                                            "Bearer " + order.customer().apiKey(),
                                            "Idempotency-Key",
                                            order.key()),
                                    order.body())
                            .status()
                    == 202;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** How long payouts waited from the request until the gateway called the bank. The two times are in two databases. */
    private static String sending(RunningSystem system, Instant since) {
        Map<UUID, Instant> requested =
                times(system.payoutsDatabase, "SELECT id, created_at FROM attempt WHERE created_at >= ?", since);
        Map<UUID, Instant> sent = times(
                system.gatewayDatabase, "SELECT attempt_id, claimed_at FROM send_task WHERE claimed_at >= ?", since);
        long[] waited = requested.entrySet().stream()
                .filter(entry -> sent.containsKey(entry.getKey()))
                .mapToLong(entry -> Duration.between(entry.getValue(), sent.get(entry.getKey()))
                        .toMillis())
                .sorted()
                .toArray();
        String p99 = waited.length == 0 ? "-" : waited[(int) Math.ceil(0.99 * waited.length) - 1] + " ms";
        return p99 + " | " + (requested.size() - waited.length);
    }

    private static Map<UUID, Instant> times(JdbcClient database, String sql, Instant since) {
        Map<UUID, Instant> times = new HashMap<>();
        database.sql(sql).param(OffsetDateTime.ofInstant(since, ZoneOffset.UTC)).query(row -> {
            times.put(
                    row.getObject(1, UUID.class),
                    row.getObject(2, OffsetDateTime.class).toInstant());
        });
        return times;
    }

    private static List<Customers.Customer> register(JdbcClient database, int accounts) {
        Customers.addBanks(database, Long.MAX_VALUE / 2, "1 min", "1 min", "6 h");
        List<Customers.Customer> customers = new ArrayList<>();
        for (int i = 0; i < accounts; i++) {
            var customer = new Customers.Customer("customer-" + i, UUID.randomUUID(), Long.MAX_VALUE / 2);
            Customers.add(database, customer);
            customers.add(customer);
        }
        return customers;
    }
}
