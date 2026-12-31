package io.github.airajena.nirnay.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** NFR-12: every alert is fired by breaking the system on purpose, with a real Prometheus and the real rules. */
@Tag("system")
class GameDayTest {

    /** Nobody can set the clock of a test machine wrong. MessagingMetricsTest gives the service a wrong clock instead. */
    private static final Set<String> CANNOT_BE_FIRED_HERE = Set.of("ClocksDiffer");

    private static final long AMOUNT = 400_000;

    private int orders;

    @Test
    void everyAlertFiresWhenItShould() throws Exception {
        Path logs = Path.of(System.getProperty("nirnay.logs"), "game-day");
        try (RunningSystem system = new RunningSystem(1, logs);
                HttpClient http = HttpClient.newHttpClient()) {
            system.start();
            Customers customers = new Customers(new SplittableRandom(1));
            customers.register(system.payoutsDatabase);
            try (Prometheus prometheus = new Prometheus(
                    Path.of(System.getProperty("nirnay.alerts")), http, system.payouts, system.gateways)) {
                await().atMost(Duration.ofSeconds(30)).until(() -> prometheus.reachable() == 4);
                assertThat(prometheus.firing()).as("nothing is broken yet").isEmpty();

                Customers.Customer customer = customers.all.get(1);
                Set<String> fired = new TreeSet<>();
                breakTheFiles(system, customer);
                breakTheBanks(system, customer);
                pretendToBeABank(system);
                sendGarbage();
                expect(
                        prometheus,
                        fired,
                        "BankDown",
                        "CaseTooOld",
                        "DeadMessage",
                        "FileBroken",
                        "FileLate",
                        "ForgedCallbacks",
                        "MoneyInDoubtTooLong",
                        "RiskLimitNearlyFull",
                        "SecondFileForOneDay",
                        "UnexplainedMoney");

                // Kafka refuses this message, so everything behind it waits.
                system.payoutsDatabase
                        .sql("INSERT INTO outbox (topic, message_key, body, created_at) VALUES ('?', '?', '{}', now())")
                        .update();
                expect(prometheus, fired, "OutboxDelay");

                system.payoutsToDatabase.stall(Duration.ofSeconds(12));
                expect(prometheus, fired, "DatabaseUnreachable");

                system.gateways.getFirst().kill();
                expect(prometheus, fired, "ServiceDown");

                Set<String> expected = prometheus.known();
                expected.removeAll(CANNOT_BE_FIRED_HERE);
                assertThat(fired).as("an alert that never fired may be broken").containsAll(expected);
            }
        }
    }

    /** One file with a row that nobody knows, which the bank replaces later, and one that is cut off. */
    private void breakTheFiles(RunningSystem system, Customers.Customer customer) {
        everythingWorks(system, "BANK_A", 0);
        everythingWorks(system, "BANK_B", 1);
        order(system, customer, "BANK_A");
        order(system, customer, "BANK_B");
        String day = system.bank.sure("GET", "/control", "").get("businessDate").stringValue();
        addRow(system, day, "FEE-1");
        system.bank.sure("POST", "/control/close-day", "");
        await("the file is loaded")
                .atMost(Duration.ofSeconds(20))
                .until(() -> count(system, "SELECT count(*) FROM bank_file WHERE bank_code = 'BANK_A'") > 0);
        addRow(system, day, "FEE-2");
    }

    private void breakTheBanks(RunningSystem system, Customers.Customer customer) {
        // Two payouts without an answer. The limit has room to refund one of them, so the other becomes a case.
        system.payoutsDatabase
                .sql("UPDATE bank_risk SET limit_paise = ? WHERE bank_code = 'BANK_D'")
                .param(AMOUNT)
                .update();
        mode(system, "BANK_D", "HANGING");
        order(system, customer, "BANK_D");
        order(system, customer, "BANK_D");

        mode(system, "BANK_C", "DOWN");
        for (int i = 0; i < 8; i++) {
            order(system, customer, "BANK_C");
        }
        // As if they were from yesterday, whose file will not come.
        system.payoutsDatabase
                .sql("UPDATE attempt SET listed_from = listed_from - 1 WHERE bank_code = 'BANK_C'")
                .update();
    }

    private static void pretendToBeABank(RunningSystem system) throws IOException, InterruptedException {
        for (int i = 0; i < 40; i++) {
            Http.Reply reply =
                    system.callbacks.call("POST", "/callbacks/BANK_C", Map.of("X-Bank-Signature", "t=1,v1=00"), "{}");
            assertThat(reply.status()).isEqualTo(401);
        }
    }

    private static void sendGarbage() throws ExecutionException, InterruptedException {
        Map<String, Object> settings = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, Infrastructure.kafkaServers());
        try (var producer = new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>("nirnay.bank-facts", "garbage", "this is no message"))
                    .get();
        }
    }

    private static void expect(Prometheus prometheus, Set<String> fired, String... alerts) {
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            fired.addAll(prometheus.firing());
            assertThat(fired).contains(alerts);
        });
    }

    private void order(RunningSystem system, Customers.Customer customer, String bank) {
        var order = new Customers.Order(customer, "game-" + orders++, bank, AMOUNT, Duration.ZERO, false);
        try {
            Http.Reply reply = system.api.call(
                    "POST",
                    "/v1/payouts",
                    Map.of("Authorization", "Bearer " + customer.apiKey(), "Idempotency-Key", order.key()),
                    order.body());
            assertThat(reply.status()).isEqualTo(202);
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void everythingWorks(RunningSystem system, String bank, int cutOffFile) {
        String path = "/control/banks/" + bank;
        JsonNode faults = system.bank.sure("GET", path, "").get("faults");
        ObjectNode none = (ObjectNode) faults;
        faults.propertyNames().forEach(name -> none.put(name, 0));
        none.put("paid", 1).put("answered", 1).put("cutOffFile", cutOffFile);
        system.bank.sure("PUT", path + "/faults", none.toString());
    }

    private static void mode(RunningSystem system, String bank, String mode) {
        system.bank.sure("PUT", "/control/banks/" + bank + "/mode", "{\"mode\": \"" + mode + "\"}");
    }

    private static void addRow(RunningSystem system, String day, String reference) {
        system.bank.sure(
                "POST",
                "/control/banks/BANK_A/files/" + day + "/rows",
                "{\"reference\": \"" + reference + "\", \"amountPaise\": 1180}");
    }

    private static long count(RunningSystem system, String sql) {
        return system.payoutsDatabase.sql(sql).query(Long.class).single();
    }
}
