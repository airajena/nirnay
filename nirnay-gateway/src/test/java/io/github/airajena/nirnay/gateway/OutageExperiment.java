package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.github.airajena.nirnay.messaging.Outbox;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Measures E3 and E4 of docs/09 with real copies of the gateway: {@code ./gradlew :nirnay-gateway:experiment}. */
@Tag("experiment")
class OutageExperiment extends GatewayTest {

    private static final int CHECKS_PER_SECOND = 40;
    private static final int NEW_PAYOUTS_PER_SECOND = 50;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JdbcTemplate batches;

    @Autowired
    private SendTaskStore tasks;

    @Autowired
    private Outbox outbox;

    /** A bank that handles some calls per second and refuses the rest, like the one in the simulation. */
    private static final class WeakBank implements AutoCloseable {

        final FakeBank server = new FakeBank();
        private final int callsPerSecond;
        private long second;
        private int calls;

        WeakBank(int callsPerSecond) {
            this.callsPerSecond = callsPerSecond;
            goDown();
        }

        void goDown() {
            server.onReference("nir", FakeBank.sends(503, ""));
        }

        void comeBack() {
            server.onReference(
                    "nir",
                    (exchange, reference) ->
                            (hasRoom() ? FakeBank.says("PAID") : FakeBank.sends(503, "")).answer(exchange, reference));
        }

        private synchronized boolean hasRoom() {
            long now = System.nanoTime() / 1_000_000_000;
            if (now != second) {
                second = now;
                calls = 0;
            }
            return ++calls <= callsPerSecond;
        }

        @Override
        public void close() {
            server.close();
        }
    }

    /** E4: do many copies stay below one limit, and do they use it up? */
    @Test
    void copies() {
        List<String> rows =
                Stream.of(1, 2, 4, 8)
                        .map(count -> CompletableFuture.supplyAsync(() -> copiesRow(count)))
                        .toList()
                        .stream()
                        .map(CompletableFuture::join)
                        .toList();

        System.out.println(
                "| Copies | Checks above the limit | Limit left unused | Most within any second of real time |");
        System.out.println("|---:|---:|---:|---:|");
        rows.forEach(System.out::println);
    }

    private String copiesRow(int count) {
        String bank = "BANK_" + UUID.randomUUID();
        try (WeakBank weak = new WeakBank(Integer.MAX_VALUE)) {
            weak.comeBack();
            addWaiting(bank, 1_500);
            // As if the bank had worked for a while, so that the limit has its highest value.
            owner.sql("INSERT INTO call_window VALUES (?, 'CHECK', date_trunc('second', now()), 40, 40, 0)")
                    .param(bank)
                    .update();
            List<Lanes> copies = start(bank, weak.server.url(), count);
            sleep(Duration.ofSeconds(20));
            copies.forEach(Lanes::stop);

            List<int[]> windows = owner.sql(
                            "SELECT allowed, used FROM call_window WHERE kind = 'CHECK' AND bank_code = ? ORDER BY second_start")
                    .param(bank)
                    .query((row, _) -> new int[] {row.getInt(1), row.getInt(2)})
                    .list();
            // The first and the last second are not complete.
            List<int[]> whole = windows.subList(2, windows.size() - 1);
            int above = whole.stream()
                    .mapToInt(w -> Math.max(0, w[1] - CHECKS_PER_SECOND))
                    .sum();
            int allowed = whole.stream().mapToInt(w -> w[0]).sum();
            int used = whole.stream().mapToInt(w -> w[1]).sum();
            assertThat(above).isZero();
            return "| %d | %d | %.1f%% | %d |"
                    .formatted(
                            count,
                            above,
                            100.0 * (allowed - used) / allowed,
                            mostWithinOneSecond(weak.server.calls("GET", "nir").stream()
                                    .map(FakeBank.Call::at)
                                    .toList()));
        }
    }

    /** E3: 1,500 payments wait for an answer when the bank comes back, and new payouts go on all the time. */
    @Test
    void outage() {
        List<String> rows = Stream.of(60, 80, 100)
                .map(capacity -> CompletableFuture.supplyAsync(() -> outageRow(capacity)))
                .toList()
                .stream()
                .map(CompletableFuture::join)
                .toList();

        System.out.println(
                "| Bank handles per second | Checks per payment | New payouts unknown | New payouts not sent in time | Time until 95 percent are answered |");
        System.out.println("|---:|---:|---:|---:|---:|");
        rows.forEach(System.out::println);
    }

    private String outageRow(int capacity) {
        String bank = "BANK_" + UUID.randomUUID();
        try (WeakBank weak = new WeakBank(capacity)) {
            List<UUID> waiting = addWaiting(bank, 1_500);
            List<Lanes> copies = start(bank, weak.server.url(), 2);
            sleep(Duration.ofSeconds(10));
            weak.comeBack();
            Instant back = Instant.now();

            List<UUID> fresh = new ArrayList<>();
            Instant answered = back;
            for (int second = 0; second < 90; second++) {
                for (int i = 0; i < NEW_PAYOUTS_PER_SECOND; i++) {
                    UUID id = UUID.randomUUID();
                    tasks.add(command(bank, id, "nir-" + id, Instant.now().plusSeconds(60)));
                    fresh.add(id);
                }
                if (answered.equals(back) && answersAmong(bank, waiting.size()) >= 0.95) {
                    answered = Instant.now();
                }
                sleep(Duration.between(Instant.now(), back.plusSeconds(second + 1)));
            }
            sleep(Duration.ofSeconds(1));
            copies.forEach(Lanes::stop);

            List<List<Kind>> results = fresh.stream()
                    .map(id -> factsAbout(id).stream().map(BankFact::kind).toList())
                    .toList();
            long unknown = results.stream()
                    .filter(kinds -> kinds.contains(Kind.TIMEOUT))
                    .count();
            long notSent = results.stream()
                    .filter(kinds -> kinds.isEmpty() || kinds.contains(Kind.NOT_SENT))
                    .count();
            return "| %d | %.2f | %.1f%% | %.1f%% | %s |"
                    .formatted(
                            capacity,
                            (double) weak.server.calls("GET", "nir").size() / waiting.size(),
                            100.0 * unknown / fresh.size(),
                            100.0 * notSent / fresh.size(),
                            answered.equals(back)
                                    ? "more than 90 s"
                                    : Duration.between(back, answered).toSeconds() + " s");
        }
    }

    private double answersAmong(String bank, int waiting) {
        return (double) jdbc.sql("""
                                SELECT count(*) FROM outbox
                                 WHERE body::TEXT LIKE :bank AND body::TEXT LIKE '%STATUS_CHECK%SUCCESS%'
                                    OR body::TEXT LIKE :bank AND body::TEXT LIKE '%SUCCESS%STATUS_CHECK%'
                                """)
                        .param("bank", "%" + bank + "%")
                        .query(Long.class)
                        .single()
                / waiting;
    }

    /** Payments that were sent and never answered. */
    private List<UUID> addWaiting(String bank, int count) {
        List<UUID> ids =
                IntStream.range(0, count).mapToObj(_ -> UUID.randomUUID()).toList();
        batches.batchUpdate(
                """
                INSERT INTO send_task VALUES (?, ?, ?, 400000, 'ben_1', 'SENDING', now(), now() + INTERVAL '30 h', now())
                """,
                ids.stream().map(id -> new Object[] {id, bank, "nir-" + id}).toList());
        batches.batchUpdate(
                "INSERT INTO check_task VALUES (?, ?, 0, now(), now() + INTERVAL '30 h', NULL)",
                ids.stream().map(id -> new Object[] {id, bank}).toList());
        return ids;
    }

    private List<Lanes> start(String bank, URI url, int count) {
        GatewaySettings settings = new GatewaySettings(
                url,
                PAYMENT_KEY,
                Duration.ofSeconds(2),
                Duration.ofMinutes(5),
                64,
                List.of(Duration.ofSeconds(90), Duration.ofSeconds(100), Duration.ofSeconds(110)),
                CHECKS_PER_SECOND,
                5,
                Duration.ofSeconds(2),
                Duration.ofMinutes(10),
                Map.of(bank, SECRET));
        CheckTaskStore checks = new CheckTaskStore(jdbc, settings);
        BankHealth health = new BankHealth(jdbc, settings);
        CallLimit limit = new CallLimit(jdbc, settings);
        Clock clock = Clock.systemUTC();
        List<Lanes> copies = IntStream.range(0, count)
                .mapToObj(_ -> {
                    BankClient client = new BankClient(settings, new SimpleMeterRegistry());
                    return new Lanes(
                            settings,
                            new Sender(transaction, tasks, checks, client, health, limit, outbox, clock),
                            new Checker(transaction, checks, client, health, limit, settings, outbox, clock));
                })
                .toList();
        copies.forEach(Lanes::start);
        return copies;
    }

    private static int mostWithinOneSecond(List<Instant> times) {
        Deque<Instant> lastSecond = new ArrayDeque<>();
        int most = 0;
        for (Instant time : times.stream().sorted().toList()) {
            lastSecond.addLast(time);
            while (!lastSecond.getFirst().plusSeconds(1).isAfter(time)) {
                lastSecond.removeFirst();
            }
            most = Math.max(most, lastSecond.size());
        }
        return most;
    }

    private static void sleep(Duration time) {
        try {
            if (time.isPositive()) {
                Thread.sleep(time);
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
