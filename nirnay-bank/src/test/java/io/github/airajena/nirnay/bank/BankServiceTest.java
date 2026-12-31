package io.github.airajena.nirnay.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.github.airajena.nirnay.sim.bank.Faults;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The banks over HTTP. An hour at the bank takes half a second here. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BankServiceTest {

    private static final int SPEED = 7_200;
    private static final Duration HANG_FOR = Duration.ofMillis(300);
    private static final String PAYMENT_KEY = "payment-key-for-tests-0123456789abcdef";
    private static final String FILE_KEY = "file-key-for-tests-0123456789abcdefghi";
    private static final String SECRET = "callback-secret-for-tests-0123456789abc";

    private record Callback(String path, String signature, String body) {}

    private static final List<Callback> CALLBACKS = new CopyOnWriteArrayList<>();
    private static final HttpServer GATEWAY = startGateway();
    private static volatile int gatewayAnswers = 204;

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String reference = "nir-" + UUID.randomUUID();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry settings) {
        settings.add("nirnay.bank.speed", () -> SPEED);
        settings.add("nirnay.bank.hang-for", () -> HANG_FOR);
        settings.add("nirnay.bank.payment-key", () -> PAYMENT_KEY);
        settings.add("nirnay.bank.file-key", () -> FILE_KEY);
        settings.add(
                "nirnay.bank.callback-url",
                () -> "http://127.0.0.1:" + GATEWAY.getAddress().getPort() + "/callbacks");
        for (String bank : List.of("A", "B", "C", "D")) {
            settings.add("nirnay.bank.banks.BANK_" + bank + ".callback-secret", () -> SECRET);
        }
    }

    private static HttpServer startGateway() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/callbacks", exchange -> {
                CALLBACKS.add(new Callback(
                        exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("X-Bank-Signature"),
                        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                exchange.sendResponseHeaders(gatewayAnswers, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @BeforeEach
    void reset() {
        gatewayAnswers = 204;
        for (String bank : List.of("BANK_A", "BANK_B", "BANK_C", "BANK_D")) {
            change(bank, node -> node);
            control("PUT", "/banks/" + bank + "/mode", "{\"mode\": \"NORMAL\"}");
            control("PUT", "/banks/" + bank + "/capacity", "{\"callsPerSecond\": 0}");
        }
    }

    @Test
    void remembersHowOftenItWasCalled() {
        pay("BANK_A", 400_000, Instant.now().plusSeconds(60));
        pay("BANK_A", 400_000, Instant.now().plusSeconds(60));
        check("BANK_A");

        assertThat(read(control("GET", "/banks/BANK_A/calls", "")).valueStream())
                .filteredOn(calls -> calls.get("reference").stringValue().equals(reference))
                .singleElement()
                .satisfies(calls -> {
                    assertThat(calls.get("payments").intValue()).isEqualTo(2);
                    assertThat(calls.get("checks").intValue()).isEqualTo(1);
                });
        assertThat(moved("BANK_A")).as("type A recognises the repeat").containsExactly(400_000L);
    }

    @Test
    void paysAndTellsTheTruthEverywhere() {
        HttpResponse<String> paid = pay("BANK_C", 400_000, Instant.now().plusSeconds(60));
        assertThat(paid.statusCode()).isEqualTo(200);
        assertThat(read(paid).get("status").stringValue()).isEqualTo("PAID");
        assertThat(read(check("BANK_C")).get("status").stringValue()).isEqualTo("PAID");
        assertThat(moved("BANK_C")).containsExactly(400_000L);

        LocalDate day = today();
        assertThat(file("BANK_C", day).statusCode()).isEqualTo(404);
        control("POST", "/close-day", "");
        assertThat(today()).isEqualTo(day.plusDays(1));
        // The file needs one to five and a half hours.
        assertThat(file("BANK_C", day).statusCode()).isEqualTo(404);
        await().until(() -> file("BANK_C", day).statusCode() == 200);

        List<String> lines = file("BANK_C", day).body().lines().toList();
        assertThat(lines.getFirst()).isEqualTo("H|1|BANK_C|" + day);
        assertThat(lines)
                .anyMatch(line ->
                        line.matches("R\\|\\d+\\|" + reference + "\\|DEBIT\\|400000\\|" + day + "T[0-9:]{8}\\+05:30"));
        assertThat(lines.getLast()).startsWith("T|" + (lines.size() - 2) + "|");
    }

    @Test
    void aQuietDayHasAnEmptyButCompleteFile() {
        LocalDate day = today().minusDays(30);

        assertThat(file("BANK_B", day).body()).isEqualTo("H|1|BANK_B|" + day + "\nT|0|0|0\n");
    }

    @Test
    void callbacksAreSignedAndRepeatedUntilTheyAreAccepted() {
        gatewayAnswers = 500;
        // Some payments have no callback, so there are several of them.
        List<String> references = IntStream.range(0, 12)
                .mapToObj(i -> reference + "-" + i)
                .peek(name -> pay("BANK_A", name, 100, Instant.now()))
                .toList();

        await().until(() -> CALLBACKS.stream().collect(Collectors.groupingBy(Callback::body)).entrySet().stream()
                .anyMatch(same ->
                        same.getKey().contains(reference) && same.getValue().size() >= 3));
        gatewayAnswers = 204;

        Callback one = CALLBACKS.stream()
                .filter(callback -> callback.body().contains(reference))
                .findFirst()
                .orElseThrow();
        assertThat(one.path()).isEqualTo("/callbacks/BANK_A");
        JsonNode body = json.readTree(one.body());
        assertThat(references).contains(body.get("reference").stringValue());
        assertThat(body.get("status").stringValue()).isEqualTo("PAID");
        assertThat(body.get("messageId").stringValue()).startsWith("c-");
        String time = one.signature().substring(2, one.signature().indexOf(','));
        assertThat(one.signature()).isEqualTo("t=" + time + ",v1=" + Callbacks.sign(SECRET, time + "." + one.body()));
    }

    /** From RFC 4231, test case 2. So the signature is right, and not only the same on both sides. */
    @Test
    void theSignatureIsHmacSha256() {
        assertThat(Callbacks.sign("Jefe", "what do ya want for nothing?"))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void aLostRequestLeavesNoTrace() {
        change("BANK_D", "lost", 1);

        assertNoAnswer(pay("BANK_D", 100, Instant.now().plusSeconds(60)));

        change("BANK_D", node -> node);
        assertThat(check("BANK_D").statusCode()).isEqualTo(404);
        assertThat(read(check("BANK_D")).get("status").stringValue()).isEqualTo("NOT_FOUND");
        assertThat(moved("BANK_D")).isEmpty();
    }

    /** The most dangerous case: silence now, and money later. */
    @Test
    void aLateRequestIsPaidAfterTheCallerGaveUp() {
        change("BANK_D", "wanders", 1);

        assertNoAnswer(pay("BANK_D", 100, Instant.now().plusSeconds(60)));

        await().until(() -> moved("BANK_D").equals(List.of(100L)));
    }

    @Test
    void onlyABankThatHonoursExpiryRejectsAnExpiredRequest() {
        for (String bank : List.of("BANK_C", "BANK_D")) {
            pay(bank, 100, Instant.now().minusSeconds(1));
        }

        assertThat(moved("BANK_C")).isEmpty();
        assertThat(moved("BANK_D")).containsExactly(100L);
    }

    @Test
    void onlyABankThatRemembersReferencesPaysOnce() {
        for (String bank : List.of("BANK_A", "BANK_D")) {
            pay(bank, 100, Instant.now().plusSeconds(60));
            pay(bank, 100, Instant.now().plusSeconds(60));
        }

        assertThat(moved("BANK_A")).containsExactly(100L);
        assertThat(moved("BANK_D")).containsExactly(100L, 100L);
    }

    @Test
    void aFailedStatusCheckSaysNothingUseful() {
        pay("BANK_A", 100, Instant.now().plusSeconds(60));
        change("BANK_A", "checkFails", 1);

        assertThat(IntStream.range(0, 30).mapToObj(_ -> check("BANK_A")).toList())
                .allSatisfy(BankServiceTest::assertNoAnswer)
                // All four kinds of trouble.
                .extracting(answer -> answer.statusCode() + answer.body().replace(reference, ""))
                .contains(
                        "200{\"reference\":\"\",\"status\":\"PENDING\"}",
                        "500",
                        "200{\"reference\":\"\",\"stat",
                        "504");
    }

    /** A bank that is back after an outage, but still weak. */
    @Test
    void aBankWithLittleRoomRefusesTheRest() {
        control("PUT", "/banks/BANK_A/capacity", "{\"callsPerSecond\": 3}");

        long refused = IntStream.range(0, 20)
                .mapToObj(_ -> check("BANK_A").statusCode())
                .filter(code -> code == 503)
                .count();

        // Twenty calls take less than three seconds, so at most nine to twelve of them find room.
        assertThat(refused).isBetween(8L, 17L);
    }

    @Test
    void aBankThatIsDownDoesNothing() {
        control("PUT", "/banks/BANK_A/mode", "{\"mode\": \"DOWN\"}");
        assertThat(pay("BANK_A", 100, Instant.now().plusSeconds(60)).statusCode())
                .isEqualTo(503);
        assertThat(check("BANK_A").statusCode()).isEqualTo(503);

        control("PUT", "/banks/BANK_A/mode", "{\"mode\": \"HANGING\"}");
        long start = System.nanoTime();
        assertThat(pay("BANK_A", 100, Instant.now().plusSeconds(60)).statusCode())
                .isEqualTo(503);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(HANG_FOR);

        assertThat(moved("BANK_A")).isEmpty();
    }

    @Test
    void aFileCanBeCutOffFirstAndCompleteLater() {
        change("BANK_B", "cutOffFile", 1);
        pay("BANK_B", 700, Instant.now().plusSeconds(60));
        LocalDate day = today();
        control("POST", "/close-day", "");

        await().pollInterval(Duration.ofMillis(20))
                .until(() -> file("BANK_B", day).statusCode() == 200);
        assertThat(file("BANK_B", day).body()).startsWith("H|").doesNotContain("\nT|");

        await().until(() -> file("BANK_B", day).body().contains("\nT|"));
        assertThat(file("BANK_B", day).body()).contains(reference);
    }

    @Test
    void aFeeChangesAFileThatWasAlreadyRead() {
        LocalDate day = today().minusDays(60);
        String before = file("BANK_D", day).body();

        control(
                "POST",
                "/banks/BANK_D/files/" + day + "/rows",
                "{\"reference\": \"FEE-" + reference + "\", \"amountPaise\": 1500}");

        assertThat(before).endsWith("T|0|0|0\n");
        assertThat(file("BANK_D", day).body())
                .contains("R|1|FEE-" + reference + "|DEBIT|1500|")
                .endsWith("T|1|1500|0\n");
        assertThat(moved("BANK_D")).containsExactly(1500L);
    }

    @Test
    void keysAreCheckedAndNotInterchangeable() {
        String payment = "/banks/BANK_A/payments/" + reference;
        String file = "/banks/BANK_A/files/" + today();

        assertThat(call("GET", payment, FILE_KEY, "").statusCode()).isEqualTo(401);
        assertThat(call("GET", file, PAYMENT_KEY, "").statusCode()).isEqualTo(401);
        assertThat(call("GET", payment, "", "").statusCode()).isEqualTo(401);
        assertThat(call("GET", payment, PAYMENT_KEY, "").statusCode()).isEqualTo(404);
        assertThat(call("GET", file, FILE_KEY, "").statusCode()).isEqualTo(404);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"reference\": \"a|b\", \"amountPaise\": 1, \"validUntil\": \"2027-01-10T10:00:00Z\"}",
                "{\"reference\": \"a\", \"amountPaise\": 0, \"validUntil\": \"2027-01-10T10:00:00Z\"}",
                "{\"reference\": \"a\", \"amountPaise\": 1}"
            })
    void refusesRequestsThatMakeNoSense(String body) {
        assertThat(call("POST", "/banks/BANK_A/payments", PAYMENT_KEY, body).statusCode())
                .isEqualTo(400);
    }

    @Test
    void unknownBanksAndFaultsAreRefused() {
        assertThat(call("GET", "/banks/BANK_X/payments/a", PAYMENT_KEY, "").statusCode())
                .isEqualTo(404);
        assertThat(call("PUT", "/control/banks/BANK_A/faults", "", "{\"lost\": 0.5}")
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void manyPaymentsAtOnceAreAllRecorded() {
        int payments = 200;
        LocalDate day = today();

        List<CompletableFuture<HttpResponse<String>>> all;
        try (var threads = Executors.newFixedThreadPool(20)) {
            all = IntStream.range(0, payments)
                    .mapToObj(i -> CompletableFuture.supplyAsync(
                            () -> pay(
                                    "BANK_C",
                                    reference + "-" + i,
                                    100,
                                    Instant.now().plusSeconds(60)),
                            threads))
                    .toList();
        }

        assertThat(all)
                .allSatisfy(answer -> assertThat(answer.join().statusCode()).isEqualTo(200));
        assertThat(moved("BANK_C")).hasSize(payments);
        control("POST", "/close-day", "");
        await().until(() -> file("BANK_C", day).statusCode() == 200);
        List<String> rows = file("BANK_C", day)
                .body()
                .lines()
                .filter(line -> line.startsWith("R|"))
                .toList();
        assertThat(rows).hasSizeGreaterThanOrEqualTo(payments);
        assertThat(IntStream.range(0, rows.size())).allMatch(i -> rows.get(i).startsWith("R|" + (i + 1) + "|"));
    }

    private static void assertNoAnswer(HttpResponse<String> response) {
        assertThat(response.body()).doesNotContain("PAID", "DECLINED", "REFUSED");
        assertThat(response.statusCode()).isNotEqualTo(404);
    }

    /** Starts from a bank without faults. */
    private void change(String bank, UnaryOperator<JsonNode> change) {
        control(
                "PUT",
                "/banks/" + bank + "/faults",
                json.writeValueAsString(change.apply(json.valueToTree(Faults.NONE))));
    }

    private void change(String bank, String fault, double probability) {
        change(bank, node -> node.asObject().put(fault, probability));
    }

    private HttpResponse<String> pay(String bank, long paise, Instant validUntil) {
        return pay(bank, reference, paise, validUntil);
    }

    private HttpResponse<String> pay(String bank, String name, long paise, Instant validUntil) {
        return call("POST", "/banks/" + bank + "/payments", PAYMENT_KEY, """
                {"reference": "%s", "amountPaise": %d, "beneficiary": "ben_1", "validUntil": "%s"}
                """.formatted(name, paise, validUntil));
    }

    private HttpResponse<String> check(String bank) {
        return call("GET", "/banks/" + bank + "/payments/" + reference, PAYMENT_KEY, "");
    }

    private HttpResponse<String> file(String bank, LocalDate day) {
        return call("GET", "/banks/" + bank + "/files/" + day, FILE_KEY, "");
    }

    /** What really moved for the references of this test. */
    private List<Long> moved(String bank) {
        JsonNode movements = read(control("GET", "/banks/" + bank + "/movements", ""));
        return Stream.iterate(0, i -> i < movements.size(), i -> i + 1)
                .map(movements::get)
                .filter(movement -> movement.get("reference").stringValue().contains(reference))
                .map(movement -> movement.get("amountPaise").longValue())
                .toList();
    }

    private LocalDate today() {
        return LocalDate.parse(read(control("GET", "", "")).get("businessDate").stringValue());
    }

    private HttpResponse<String> control(String method, String path, String body) {
        HttpResponse<String> response = call(method, "/control" + path, "", body);
        assertThat(response.statusCode()).as(response.body()).isLessThan(300);
        return response;
    }

    private JsonNode read(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private HttpResponse<String> call(String method, String path, String key, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
