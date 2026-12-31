package io.github.airajena.nirnay.gateway;

import io.github.airajena.nirnay.messaging.Message.BankFact.Kind;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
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

    private record Response(int code, String body) {

        private static final int LONGEST_BODY = 16 * 1024;

        static Response of(ClassicHttpResponse response) throws IOException {
            HttpEntity entity = response.getEntity();
            byte[] body = entity == null ? new byte[0] : entity.getContent().readNBytes(LONGEST_BODY + 1);
            if (body.length > LONGEST_BODY) {
                throw new IOException("the answer is too long");
            }
            return new Response(response.getCode(), new String(body, StandardCharsets.UTF_8));
        }
    }

    private final GatewaySettings settings;
    private final MeterRegistry metrics;
    private final JsonMapper json = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private final Map<String, CloseableHttpClient> clients = new HashMap<>();
    private final ExecutorService calls = Executors.newCachedThreadPool(
            Thread.ofPlatform().name("bank-call-", 0).daemon().factory());

    BankClient(GatewaySettings settings, MeterRegistry metrics) {
        this.settings = settings;
        this.metrics = metrics;
        // Banks share nothing, not even connections.
        settings.callbackSecrets().keySet().forEach(bank -> clients.put(bank, newClient(settings)));
    }

    /**
     * The client of the JDK repeats a GET whose connection breaks, and that cannot be turned off. Such a check would be
     * missing in every count and limit, just when the bank is in trouble (found by the system test).
     */
    private static CloseableHttpClient newClient(GatewaySettings settings) {
        Timeout timeout = Timeout.of(settings.callTimeout());
        // Shorter than the whole call, so that we learn for sure that there was no connection.
        Timeout connecting = Timeout.of(settings.callTimeout().dividedBy(2));
        // One lane sends and one lane asks.
        int connections = 2 * settings.callsPerBank();
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setMaxConnTotal(connections)
                        .setMaxConnPerRoute(connections)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(connecting)
                                .setSocketTimeout(timeout)
                                // A payment on a connection that the bank has closed already would be in doubt for
                                // hours.
                                .setValidateAfterInactivity(TimeValue.ZERO_MILLISECONDS)
                                .build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(connecting)
                        .build())
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAuthCaching()
                .build();
    }

    /** Sends a payment. The caller has to make sure that this happens only once. */
    Answer pay(SendTask task) {
        String body = json.writeValueAsString(new PaymentRequest(
                task.bankReference(), task.amountPaise(), task.beneficiaryToken(), task.sendBefore()));
        HttpPost request = new HttpPost(address(task.bankCode(), ""));
        request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
        return measured(task.bankCode(), "pay", () -> call(task.bankCode(), task.bankReference(), request));
    }

    Answer find(String bankCode, String reference) {
        return measured(
                bankCode, "check", () -> call(bankCode, reference, new HttpGet(address(bankCode, "/" + reference))));
    }

    private String address(String bankCode, String path) {
        return settings.bankUrl() + "/" + bankCode + "/payments" + path;
    }

    /** Calls, and measures how long it took and whether it helped. */
    private Answer measured(String bankCode, String kind, Supplier<Answer> call) {
        Timer.Sample start = Timer.start(metrics);
        Answer answer = call.get();
        String result = answer.isUsable() ? "answer" : answer.reached() ? "silence" : "no-connection";
        start.stop(metrics.timer("nirnay.bank.call", "bank", bankCode, "kind", kind, "result", result));
        return answer;
    }

    private Answer call(String bankCode, String reference, HttpUriRequestBase request) {
        CloseableHttpClient client = clients.get(bankCode);
        if (client == null) {
            throw new IllegalArgumentException("we do not know the bank " + bankCode);
        }
        request.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + settings.paymentKey());
        Duration timeout = settings.callTimeout();
        // The timeouts of a client start again with every byte, and a bank can also be slow in the middle of a body.
        Future<Response> call = calls.submit(() -> client.execute(request, Response::of));
        try {
            return read(call.get(timeout.toMillis(), TimeUnit.MILLISECONDS), reference);
        } catch (TimeoutException e) {
            request.cancel();
            return nothing("no answer in " + timeout.toMillis() + " ms");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (neverConnected(cause)) {
                return new Answer(Kind.TIMEOUT, "no connection", false);
            }
            if (cause instanceof IOException) {
                return nothing(cause.getClass().getSimpleName());
            }
            throw new IllegalStateException("the call failed in an unexpected way", cause);
        } catch (InterruptedException e) {
            request.cancel();
            Thread.currentThread().interrupt();
            return nothing("interrupted");
        }
    }

    /** Connecting took too long, or nobody listens. The request itself was never written. */
    private static boolean neverConnected(@Nullable Throwable cause) {
        return cause instanceof ConnectException
                || cause instanceof ConnectTimeoutException
                || cause instanceof ConnectionRequestTimeoutException;
    }

    private Answer read(Response response, String reference) {
        int code = response.code();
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
