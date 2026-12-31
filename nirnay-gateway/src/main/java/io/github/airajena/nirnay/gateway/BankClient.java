package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the banks. Only a complete and valid answer about our own reference means anything. Everything else becomes
 * {@link Kind#TIMEOUT}, which proves nothing (docs/05 §2).
 */
@Component
class BankClient {

    /**
     * What we heard.
     *
     * @param detail why there is no usable answer
     * @param reached false if there was not even a connection. Then the bank provably got nothing
     */
    record Answer(Kind kind, @Nullable String detail, boolean reached) {

        static Answer of(Kind kind) {
            return new Answer(kind, null, true);
        }

        /** Whether the bank told us something, even if it was "still pending". */
        boolean isUsable() {
            return detail == null;
        }

        boolean isFinal() {
            return kind == Kind.SUCCESS || kind == Kind.DECLINED || kind == Kind.REFUSED;
        }
    }

    private record PaymentRequest(String reference, long amountPaise, String beneficiary, Instant validUntil) {}

    private record PaymentStatus(
            @Nullable String reference, @Nullable String status) {}

    private static final int LONGEST_BODY = 16 * 1024;

    private final GatewaySettings settings;
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private final Map<String, HttpClient> clients = new HashMap<>();

    BankClient(GatewaySettings settings) {
        this.settings = settings;
        // Banks share nothing, not even connections.
        settings.callbackSecrets()
                .keySet()
                .forEach(bank -> clients.put(
                        bank,
                        HttpClient.newBuilder()
                                .version(HttpClient.Version.HTTP_1_1)
                                .connectTimeout(settings.callTimeout())
                                .build()));
    }

    /** Sends a payment. The caller has to make sure that this happens only once. */
    Answer pay(SendTask task) {
        String body = json.writeValueAsString(new PaymentRequest(
                task.bankReference(), task.amountPaise(), task.beneficiaryToken(), task.sendBefore()));
        return call(
                task.bankCode(),
                task.bankReference(),
                request(task.bankCode(), "")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build());
    }

    Answer find(String bankCode, String reference) {
        return call(bankCode, reference, request(bankCode, "/" + reference).build());
    }

    private HttpRequest.Builder request(String bankCode, String path) {
        return HttpRequest.newBuilder(URI.create(settings.bankUrl() + "/" + bankCode + "/payments" + path))
                .header("Authorization", "Bearer " + settings.paymentKey());
    }

    private Answer call(String bankCode, String reference, HttpRequest request) {
        HttpClient client = clients.get(bankCode);
        if (client == null) {
            throw new IllegalArgumentException("we do not know the bank " + bankCode);
        }
        Duration timeout = settings.callTimeout();
        // HttpRequest.timeout() ends with the headers, and a bank can also be slow in the middle of a body.
        CompletableFuture<HttpResponse<byte[]>> call =
                client.sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), LONGEST_BODY));
        try {
            return read(call.get(timeout.toMillis(), TimeUnit.MILLISECONDS), reference);
        } catch (TimeoutException e) {
            call.cancel(true);
            return nothing("no answer in " + timeout.toMillis() + " ms");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            // Connecting took too long, or nobody listens. The request itself was never written.
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return new Answer(Kind.TIMEOUT, "no connection", false);
            }
            if (cause instanceof IOException) {
                return nothing(cause.getClass().getSimpleName());
            }
            throw new IllegalStateException("the call failed in an unexpected way", cause);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return nothing("interrupted");
        }
    }

    private Answer read(HttpResponse<byte[]> response, String reference) {
        int code = response.statusCode();
        if (code != 200 && code != 404) {
            return nothing("HTTP " + code);
        }
        PaymentStatus body;
        try {
            body = json.readValue(response.body(), PaymentStatus.class);
        } catch (JacksonException e) {
            return nothing("HTTP " + code + " with a broken body");
        }
        // Some proxy or a wrong address can answer 404 as well. "Not found" may prove something, so it must be meant.
        if (body == null || body.status() == null || !reference.equals(body.reference())) {
            return nothing("HTTP " + code + " about something else");
        }
        Kind kind = kindOf(body.status());
        return (kind == Kind.NOT_FOUND) == (code == 404)
                ? Answer.of(kind)
                : nothing("HTTP " + code + " with status " + kind);
    }

    /** Also for callbacks. An unknown word proves nothing. */
    static Kind kindOf(String status) {
        return switch (status) {
            case "PAID" -> Kind.SUCCESS;
            case "DECLINED" -> Kind.DECLINED;
            case "REFUSED" -> Kind.REFUSED;
            case "NOT_FOUND" -> Kind.NOT_FOUND;
            case "PENDING" -> Kind.PENDING;
            default -> Kind.TIMEOUT;
        };
    }

    private static Answer nothing(String why) {
        return new Answer(Kind.TIMEOUT, why, true);
    }
}
