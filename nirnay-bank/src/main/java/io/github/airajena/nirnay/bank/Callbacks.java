package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.sim.bank.Answer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Tells the gateway about results, signed as in docs/05 §4. */
@Component
class Callbacks {

    private record Message(String messageId, String reference, String status, String bankTime) {}

    /** After that the bank gives up. Our daily file tells the truth anyway. */
    private static final int MOST_TRIES = 6;

    private static final Duration FIRST_PAUSE = Duration.ofSeconds(10);

    private final BankSettings settings;
    private final BankClock clock;
    private final JsonMapper json;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    Callbacks(BankSettings settings, BankClock clock, JsonMapper json) {
        this.settings = settings;
        this.clock = clock;
        this.json = json;
    }

    /** Sends one message, perhaps several times. A repeat keeps its ID. */
    void send(String bankCode, String secret, String reference, Answer answer, int copies) {
        String body = json.writeValueAsString(new Message(
                "c-" + UUID.randomUUID(),
                reference,
                answer.name(),
                Clock.systemUTC().instant().toString()));
        for (int i = 0; i < copies; i++) {
            deliver(bankCode, secret, body, 1);
        }
    }

    private void deliver(String bankCode, String secret, String body, int attempt) {
        if (!isAccepted(bankCode, secret, body) && attempt < MOST_TRIES) {
            clock.after(
                    FIRST_PAUSE.multipliedBy(1L << (2 * attempt)), () -> deliver(bankCode, secret, body, attempt + 1));
        }
    }

    private boolean isAccepted(String bankCode, String secret, String body) {
        long time = Clock.systemUTC().instant().getEpochSecond();
        HttpRequest request = HttpRequest.newBuilder(URI.create(settings.callbackUrl() + "/" + bankCode))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Bank-Signature", "t=" + time + ",v1=" + sign(secret, time + "." + body))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 204;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    static String sign(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("every JDK has HmacSHA256", e);
        }
    }
}
