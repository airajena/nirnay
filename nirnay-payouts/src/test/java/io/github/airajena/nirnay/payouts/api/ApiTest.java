package io.github.airajena.nirnay.payouts.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.payouts.ServiceTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The HTTP API from outside. Every answer is also compared with {@code openapi.yaml}. */
abstract class ApiTest extends ServiceTest {

    static final Contract CONTRACT = new Contract();
    private static final JsonMapper JSON = new JsonMapper();

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    static String newKey(String owner, String role) {
        String key = ApiKeys.newKey();
        ServiceTest.owner
                .sql("INSERT INTO api_key (key_sha256, owner, role) VALUES (?, ?, ?)")
                .params(ApiKeys.hash(key), owner, role)
                .update();
        return key;
    }

    static void assertProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(json(response).get("code").asString()).isEqualTo(code);
    }

    HttpResponse<String> post(String apiKey, String path, String idempotencyKey, String body) {
        return send(
                apiKey, request(path).header("Idempotency-Key", idempotencyKey).POST(json(body)));
    }

    HttpResponse<String> get(String apiKey, String path) {
        return send(apiKey, request(path).GET());
    }

    HttpResponse<String> send(@Nullable String apiKey, HttpRequest.Builder request) {
        HttpResponse<String> response = raw(apiKey, request);
        CONTRACT.check(response.request().method(), response.uri().getPath(), response);
        return response;
    }

    HttpResponse<String> raw(@Nullable String apiKey, HttpRequest.Builder request) {
        if (apiKey != null) {
            request.header("Authorization", "Bearer " + apiKey);
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
    }

    static HttpRequest.BodyPublisher json(String body) {
        return HttpRequest.BodyPublishers.ofString(body);
    }

    static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }
}
