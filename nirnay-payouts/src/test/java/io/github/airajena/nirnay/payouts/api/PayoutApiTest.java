package io.github.airajena.nirnay.payouts.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.StoredFact;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

/** The HTTP API as a client sees it. */
class PayoutApiTest extends ApiTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");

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

    @Test
    void refusesHugeRequests() {
        assertProblem(post(clientKey, "k1", " ".repeat(20_000)), 400, "INVALID_REQUEST");
        // Sent in pieces, without saying how long it will be.
        var endless = HttpRequest.BodyPublishers.fromPublisher(json(body(client.account(), 400_000)));
        assertProblem(
                send(
                        clientKey,
                        request("/v1/payouts").header("Idempotency-Key", "k1").POST(endless)),
                400,
                "INVALID_REQUEST");
    }

    /** A new endpoint must not be open by accident, so even unknown paths need a key. */
    @Test
    void nothingIsOpen() {
        assertThat(raw(null, request("/actuator/health").GET()).statusCode()).isEqualTo(401);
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
        Infrastructure.whileDatabaseIsFrozen(() -> {
            assertProblem(post(clientKey, "k1", body), 503, "UNAVAILABLE");
        });
        assertThat(post(clientKey, "k1", body).statusCode()).isEqualTo(202);
    }

    private static String body(UUID account, long paise) {
        return """
                {"accountId": "%s", "amountPaise": %d, "bankCode": "%s", "beneficiaryToken": "ben_9f31c2"}
                """.formatted(account, paise, BANK);
    }

    private HttpResponse<String> post(String apiKey, String idempotencyKey, String body) {
        return post(apiKey, "/v1/payouts", idempotencyKey, body);
    }
}
