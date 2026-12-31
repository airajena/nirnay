package io.github.airajena.nirnay.payouts.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.ServiceTest;
import io.github.airajena.nirnay.payouts.StoredFact;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP API as a client sees it. Every answer is also compared with {@code openapi.yaml}. */
class PayoutApiTest extends ServiceTest {

    private static final Contract CONTRACT = new Contract();
    private static final JsonMapper JSON = new JsonMapper();
    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    private Client client;
    private String clientKey;

    @BeforeEach
    void createClient() {
        client = newClient(Money.ofPaise(1_000_000));
        clientKey = newKey(client.name(), "CLIENT");
    }

    @Test
    void acceptsAPayoutAndReportsItsStatus() {
        HttpResponse<String> created = post(clientKey, "k1", body(client.account(), 400_000));

        assertThat(created.statusCode()).isEqualTo(202);
        JsonNode payout = json(created);
        assertThat(payout.get("status").asString()).isEqualTo("PROCESSING");
        assertThat(payout.get("provisional").asBoolean()).isTrue();
        assertThat(payout.get("createdAt").asString()).endsWith("+05:30");
        String location = created.headers().firstValue("Location").orElseThrow();
        assertThat(location).isEqualTo("/v1/payouts/" + payout.get("id").asString());

        HttpResponse<String> read = get(clientKey, location);
        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(json(read)).isEqualTo(payout);
    }

    @Test
    void repeatingARequestReturnsTheSamePayout() {
        String body = body(client.account(), 400_000);

        assertThat(json(post(clientKey, "k1", body))).isEqualTo(json(post(clientKey, "k1", body)));
        assertProblem(post(clientKey, "k1", body(client.account(), 400_001)), 422, "IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void refusesMoreThanTheBalance() {
        assertProblem(post(clientKey, "k1", body(client.account(), 1_000_001)), 409, "INSUFFICIENT_BALANCE");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "nonsense",
                "{}",
                "[]",
                "{'accountId': 'ACCOUNT', 'amountPaise': 0, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': -5, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': 1.5, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': 99999999999999999999, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b'}",
                "{'accountId': 'not-an-id', 'amountPaise': 5, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': 5, 'bankCode': 'BANK_C'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': 5, 'bankCode': 'BANK_C', 'beneficiaryToken': 'a b'}",
                "{'accountId': 'ACCOUNT', 'amountPaise': 5, 'bankCode': 'BANK_C', 'beneficiaryToken': 'b', 'amuont': 1}"
            })
    void refusesBadBodies(String template) {
        String body =
                template.replace('\'', '"').replace("ACCOUNT", client.account().toString());

        assertProblem(post(clientKey, "k1", body), 400, "INVALID_REQUEST");
        if (body.startsWith("{") && !body.contains("99999999999999999999")) {
            assertThat(CONTRACT.acceptsRequest("PayoutRequest", body)).isFalse();
        }
    }

    @Test
    void refusesARequestWithoutAUsableKey() {
        String body = body(client.account(), 400_000);

        assertProblem(send(clientKey, request("/v1/payouts").POST(json(body))), 400, "INVALID_REQUEST");
        assertProblem(post(clientKey, "x".repeat(101), body), 400, "INVALID_REQUEST");
    }

    @Test
    void refusesUnknownBanks() {
        String body = body(client.account(), 400_000).replace(BANK, "BANK_X");

        assertProblem(post(clientKey, "k1", body), 400, "INVALID_REQUEST");
    }

    /** "Not yours" and "does not exist" are the same answer, or an ID would reveal something. */
    @Test
    void hidesWhatBelongsToOthers() {
        Client other = newClient(Money.ofPaise(1_000_000));
        String otherKey = newKey(other.name(), "CLIENT");
        String path = post(otherKey, "k1", body(other.account(), 400_000))
                .headers()
                .firstValue("Location")
                .orElseThrow();

        HttpResponse<String> foreign = get(clientKey, path);
        HttpResponse<String> missing = get(clientKey, "/v1/payouts/" + UUID.randomUUID());

        assertProblem(foreign, 404, "NOT_FOUND");
        assertThat(json(foreign).get("detail")).isEqualTo(json(missing).get("detail"));
        assertProblem(get(clientKey, path + "/explanation"), 404, "NOT_FOUND");
        assertProblem(get(clientKey, "/v1/payouts/not-an-id"), 404, "NOT_FOUND");
        assertProblem(post(clientKey, "k2", body(other.account(), 400_000)), 404, "NOT_FOUND");
    }

    @Test
    void needsAValidKeyWithTheRightRole() {
        String body = body(client.account(), 400_000);
        String operatorKey = newKey("asha", "OPERATOR");

        assertProblem(post("wrong", "k1", body), 401, "UNAUTHENTICATED");
        assertProblem(send(null, request("/v1/payouts").POST(json(body))), 401, "UNAUTHENTICATED");
        assertProblem(post(operatorKey, "k1", body), 403, "FORBIDDEN");
    }

    /** A new endpoint must not be open by accident, so even unknown paths need a key. */
    @Test
    void onlyTheHealthCheckIsOpen() throws Exception {
        assertThat(raw(null, request("/actuator/health").GET()).statusCode()).isEqualTo(200);
        assertThat(raw(null, request("/anything").GET()).statusCode()).isEqualTo(401);
        assertThat(raw(clientKey, request("/anything").GET()).statusCode()).isEqualTo(404);
    }

    /** FR-5, with the story of docs/04: silence, a second attempt, and a file that names another amount. */
    @Test
    void explainsHowAStatusCameAbout() {
        String path = post(clientKey, "k1", body(client.account(), 400_000))
                .headers()
                .firstValue("Location")
                .orElseThrow();
        UUID payout = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        UUID first = attemptsOf(payout).getFirst();
        facts.learn(StoredFact.message(first, FactKind.TIMEOUT, StoredFact.Source.REPLY, "reply", NOW));
        facts.learn(StoredFact.message(first, FactKind.DECLINED, StoredFact.Source.CALLBACK, "c-1", NOW));
        UUID second = attemptsOf(payout).get(1);
        facts.learn(StoredFact.fileRow(
                second, FactKind.SETTLED, Money.ofPaise(400_100), new RowId(LocalDate.of(2027, 1, 10), 1), NOW));

        JsonNode forClient = json(get(clientKey, path + "/explanation"));
        JsonNode forOperator = json(get(newKey("asha", "OPERATOR"), path + "/explanation"));

        assertThat(forClient.at("/status").asString()).isEqualTo("PAID");
        assertThat(forClient.at("/attempts/0/ruling").asString()).isEqualTo("PROVEN_NOT_PAID");
        assertThat(forClient.at("/attempts/0/history/0/what").asString()).isEqualTo("TIMEOUT");
        assertThat(forClient.at("/attempts/0/history/0/proves").asString()).isEqualTo("nothing");
        assertThat(forClient.at("/attempts/1/ruling").asString()).isEqualTo("FILE_SHOWS_PAYMENT");
        assertThat(forClient.at("/attempts/1/history/0/amountPaise").asLong()).isEqualTo(400_100);
        assertThat(forClient.has("books")).isFalse();
        assertThat(forOperator.at("/books/bank").asLong()).isEqualTo(-400_100);
        assertThat(forOperator.at("/books/risk").asLong()).isEqualTo(100);
    }

    /** I2: nothing is accepted that could be lost, and the client can repeat the request later. */
    @Test
    void answers503WhileTheDatabaseIsGone() {
        String body = body(client.account(), 400_000);
        var docker = POSTGRES.getDockerClient();
        docker.pauseContainerCmd(POSTGRES.getContainerId()).exec();
        try {
            assertProblem(post(clientKey, "k1", body), 503, "UNAVAILABLE");
        } finally {
            docker.unpauseContainerCmd(POSTGRES.getContainerId()).exec();
        }
        assertThat(post(clientKey, "k1", body).statusCode()).isEqualTo(202);
    }

    private static String newKey(String owner, String role) {
        String key = ApiKeys.newKey();
        ServiceTest.owner
                .sql("INSERT INTO api_key (key_sha256, owner, role) VALUES (?, ?, ?)")
                .params(ApiKeys.hash(key), owner, role)
                .update();
        return key;
    }

    private static String body(UUID account, long paise) {
        return """
                {"accountId": "%s", "amountPaise": %d, "bankCode": "%s", "beneficiaryToken": "ben_9f31c2"}
                """.formatted(account, paise, BANK);
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(json(response).get("code").asString()).isEqualTo(code);
    }

    private HttpResponse<String> post(String apiKey, String idempotencyKey, String body) {
        return send(
                apiKey,
                request("/v1/payouts").header("Idempotency-Key", idempotencyKey).POST(json(body)));
    }

    private HttpResponse<String> get(String apiKey, String path) {
        return send(apiKey, request(path).GET());
    }

    private HttpResponse<String> send(@Nullable String apiKey, HttpRequest.Builder request) {
        HttpResponse<String> response = raw(apiKey, request);
        CONTRACT.check(response.request().method(), response.uri().getPath(), response);
        return response;
    }

    private HttpResponse<String> raw(@Nullable String apiKey, HttpRequest.Builder request) {
        if (apiKey != null) {
            request.header("Authorization", "Bearer " + apiKey);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
    }

    private static HttpRequest.BodyPublisher json(String body) {
        return HttpRequest.BodyPublishers.ofString(body);
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }
}
