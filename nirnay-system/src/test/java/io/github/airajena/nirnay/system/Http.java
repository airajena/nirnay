package io.github.airajena.nirnay.system;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls one address and reads JSON. */
final class Http {

    record Reply(int status, JsonNode body) {}

    private static final JsonMapper JSON = new JsonMapper();
    private static final Duration PATIENCE = Duration.ofSeconds(4);

    private final HttpClient client;
    private final String address;

    Http(HttpClient client, int port) {
        this.client = client;
        this.address = "http://127.0.0.1:" + port;
    }

    /** Exactly one try. An {@link IOException} means that we do not know whether it arrived. */
    Reply call(String method, String path, Map<String, String> headers, String body)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(address + path))
                .timeout(PATIENCE)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    /** For addresses that always work. */
    JsonNode sure(String method, String path, String body) {
        try {
            Reply reply = call(method, path, Map.of(), body);
            if (reply.status() >= 300) {
                throw new AssertionError(method + " " + path + " gave " + reply);
            }
            return reply.body();
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(method + " " + path, e);
        }
    }
}
