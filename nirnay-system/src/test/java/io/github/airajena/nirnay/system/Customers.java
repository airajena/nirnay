package io.github.airajena.nirnay.system;

import io.github.airajena.nirnay.system.Http.Reply;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Customers who request payouts, and repeat a request until they get an answer. */
final class Customers {

    static final String OPERATOR_KEY = "nir_operator-of-the-system-test";
    static final String CLIENT_KEY_START = "nir_key-of-";
    static final String BENEFICIARY = "ben_of-the-system-test";

    /** @param balancePaise what they had before the run */
    record Customer(String name, UUID account, long balancePaise) {
        String apiKey() {
            return CLIENT_KEY_START + name;
        }
    }

    record Order(Customer customer, String key, String bankCode, long amountPaise, Duration after, boolean twice) {
        String body() {
            return """
                    {"accountId": "%s", "amountPaise": %d, "bankCode": "%s", "beneficiaryToken": "%s"}
                    """.formatted(customer.account(), amountPaise, bankCode, BENEFICIARY);
        }
    }

    /** @param payouts every payout ID that any answer to this order named. More than one is a mistake of ours */
    record Answer(Order order, Set<UUID> payouts) {}

    private static final int CUSTOMERS = 12;
    private static final int ORDERS = 60;
    private static final Duration ORDERS_FOR = Duration.ofSeconds(5);
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final long RISK_LIMIT_PAISE = 800_000;

    final List<Customer> all;
    final List<Order> orders;

    Customers(SplittableRandom random) {
        List<Customer> customers = new ArrayList<>();
        for (int i = 0; i < CUSTOMERS; i++) {
            // Some cannot pay for all their orders.
            customers.add(new Customer("customer-" + i, UUID.randomUUID(), i % 4 == 0 ? 500_000 : 100_000_000));
        }
        List<Order> planned = new ArrayList<>();
        for (int i = 0; i < ORDERS; i++) {
            planned.add(new Order(
                    customers.get(random.nextInt(CUSTOMERS)),
                    "order-" + i,
                    RunningSystem.BANKS.get(random.nextInt(RunningSystem.BANKS.size())),
                    random.nextLong(100, 400_001),
                    Duration.ofMillis(random.nextLong(ORDERS_FOR.toMillis())),
                    random.nextInt(5) == 0));
        }
        all = List.copyOf(customers);
        orders = List.copyOf(planned);
    }

    /** Banks behave exactly as their profiles say, so nobody may be paid twice. */
    void register(JdbcClient database) {
        // Two days is longer than any request travels, and covers the days that the test ends early.
        addBanks(database, RISK_LIMIT_PAISE, "4 s", "1 s", "48 h");
        all.forEach(customer -> add(database, customer));
        addKey(database, OPERATOR_KEY, "asha", "OPERATOR");
    }

    static void addBanks(
            JdbcClient database, long riskLimitPaise, String sendValidFor, String notFoundMargin, String maxWander) {
        RunningSystem.BANKS.forEach(bank -> {
            database.sql("INSERT INTO bank_risk (bank_code, limit_paise) VALUES (?, ?)")
                    .params(bank, riskLimitPaise)
                    .update();
            database.sql("INSERT INTO bank_profile VALUES (?, 1, ?, ?::INTERVAL, ?::INTERVAL, ?::INTERVAL)")
                    .params(bank, bank.equals("BANK_C"), sendValidFor, notFoundMargin, maxWander)
                    .update();
        });
    }

    static void add(JdbcClient database, Customer customer) {
        database.sql("INSERT INTO account (id, client_id, available_paise) VALUES (?, ?, ?)")
                .params(customer.account(), customer.name(), customer.balancePaise())
                .update();
        addKey(database, customer.apiKey(), customer.name(), "CLIENT");
    }

    private static void addKey(JdbcClient database, String key, String owner, String role) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            database.sql("INSERT INTO api_key (key_sha256, owner, role) VALUES (?, ?, ?)")
                    .params(hash, owner, role)
                    .update();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /** Sends all orders, and returns when each has a real answer. */
    List<Answer> orderEverything(Http api) {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Answer>> answers = orders.stream()
                    .map(order -> threads.submit(() -> {
                        Thread.sleep(order.after());
                        Set<UUID> payouts = new HashSet<>();
                        request(api, order).ifPresent(payouts::add);
                        if (order.twice()) {
                            request(api, order).ifPresent(payouts::add);
                        }
                        return new Answer(order, payouts);
                    }))
                    .toList();
            List<Answer> all = new ArrayList<>();
            for (Future<Answer> answer : answers) {
                all.add(answer.get());
            }
            return all;
        } catch (InterruptedException | ExecutionException e) {
            throw new AssertionError("an order got no answer", e);
        }
    }

    /** Empty if the balance is too low. */
    private static Optional<UUID> request(Http api, Order order) throws InterruptedException {
        long giveUpAt = System.nanoTime() + PATIENCE.toNanos();
        String last = "";
        while (System.nanoTime() < giveUpAt) {
            try {
                Reply reply = api.call(
                        "POST",
                        "/v1/payouts",
                        Map.of("Authorization", "Bearer " + order.customer().apiKey(), "Idempotency-Key", order.key()),
                        order.body());
                if (reply.status() == 202) {
                    return Optional.of(UUID.fromString(reply.body().get("id").stringValue()));
                }
                if (reply.status() == 409) {
                    return Optional.empty();
                }
                if (reply.status() < 500) {
                    throw new AssertionError(order + " was refused: " + reply);
                }
                last = reply.toString();
            } catch (IOException e) {
                last = e.toString();
            }
            Thread.sleep(200);
        }
        throw new AssertionError(order + " got no answer in " + PATIENCE + ", last: " + last);
    }
}
