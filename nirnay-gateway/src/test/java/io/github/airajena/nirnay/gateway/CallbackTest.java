package io.github.airajena.nirnay.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.airajena.nirnay.messaging.Message.BankFact;
import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.github.airajena.nirnay.messaging.Message.BankFact.Source;
import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Callbacks are believed only if the bank signed them just now (docs/05 §4, B14). */
class CallbackTest extends GatewayTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SendTaskStore tasks;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String messageId = "c-" + UUID.randomUUID();

    @BeforeEach
    void addTask() {
        // Expired at once, so the service does not send it.
        tasks.add(command("BANK_A", attempt, reference, Instant.now().minusSeconds(1)));
    }

    @Test
    void aSignedCallbackBecomesAFact() {
        assertThat(callBack("BANK_A", body("PAID"), SECRET, Instant.now())).isEqualTo(204);

        BankFact fact = callbackFacts(attempt.toString()).getFirst();
        assertThat(fact.kind()).isEqualTo(Kind.SUCCESS);
        assertThat(fact.attemptId()).isEqualTo(attempt);
        assertThat(fact.sourceKey()).isEqualTo(messageId);
        assertThat(fact.bankTime()).isEqualTo(Instant.parse("2027-01-10T04:30:03Z"));
    }

    @Test
    void anUnknownReferenceIsPassedOnWithoutAGuess() {
        String unknown = body("PAID").replace(reference, "nir-somebody-else");

        assertThat(callBack("BANK_A", unknown, SECRET, Instant.now())).isEqualTo(204);
        // The reference exists, but at another bank.
        assertThat(callBack("BANK_B", body("PAID"), SECRET, Instant.now())).isEqualTo(204);

        assertThat(callbackFacts(messageId))
                .extracting(BankFact::attemptId, BankFact::bankCode, BankFact::bankReference)
                .containsExactly(tuple(null, "BANK_A", "nir-somebody-else"), tuple(null, "BANK_B", reference));
    }

    @Test
    void nothingIsStoredWithoutAValidSignature() {
        String body = body("PAID");

        assertThat(callBack("BANK_A", body, SECRET + "x", Instant.now())).isEqualTo(401);
        assertThat(callBack("BANK_A", body, SECRET, Instant.now().minus(Duration.ofMinutes(6))))
                .isEqualTo(401);
        assertThat(callBack("BANK_X", body, SECRET, Instant.now())).isEqualTo(401);
        assertThat(post("BANK_A", body, null)).isEqualTo(401);

        assertThat(callbackFacts(attempt.toString())).isEmpty();
        assertThat(callbackFacts(messageId)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "null", "{\"messageId\": \"c-1\", \"reference\": \"r\"}", "no json"})
    void refusesWhatItCannotRead(String body) {
        assertThat(callBack("BANK_A", body, SECRET, Instant.now())).isEqualTo(400);
    }

    /** "Not found" counts from the moment of our question, and nobody asked. */
    @Test
    void refusesNotFound() {
        assertThat(callBack("BANK_A", body("NOT_FOUND"), SECRET, Instant.now())).isEqualTo(400);
    }

    @Test
    void refusesHugeBodies() {
        assertThat(callBack("BANK_A", " ".repeat(20_000), SECRET, Instant.now()))
                .isEqualTo(413);
    }

    /** A "yes" would be a lie, and the bank would never try again. */
    @Test
    void saysNoWhileItCannotStoreAnything() {
        Infrastructure.whileDatabaseIsFrozen(() -> assertThat(callBack("BANK_A", body("PAID"), SECRET, Instant.now()))
                .isEqualTo(503));

        assertThat(callBack("BANK_A", body("PAID"), SECRET, Instant.now())).isEqualTo(204);
    }

    private String body(String status) {
        return """
                {"messageId": "%s", "reference": "%s", "status": "%s", "bankTime": "2027-01-10T10:00:03+05:30"}
                """.formatted(messageId, reference, status);
    }

    private List<BankFact> callbackFacts(String key) {
        return owner
                .sql("SELECT body::TEXT FROM outbox WHERE message_key = :key ORDER BY id")
                .param("key", key)
                .query(String.class)
                .list()
                .stream()
                .map(text -> (BankFact) codec.decode(text))
                .filter(fact -> fact.source() == Source.CALLBACK)
                .toList();
    }

    private int callBack(String bank, String body, String secret, Instant signedAt) {
        long time = signedAt.getEpochSecond();
        return post(bank, body, "t=" + time + ",v1=" + sign(secret, time + "." + body));
    }

    private int post(String bank, String body, @Nullable String signature) {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/callbacks/" + bank))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) {
            request.header("X-Bank-Signature", signature);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String sign(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
