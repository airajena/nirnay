package io.github.airajena.nirnay.system;

import io.github.airajena.nirnay.system.Http.Reply;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import tools.jackson.databind.JsonNode;

/** The person who works on review cases, through the API and nothing else. */
final class Operator {

    private static final int CONFLICT = 409;

    private final Http api;
    private final SplittableRandom random;
    private final Map<String, String> puzzles = new HashMap<>();
    private int closed;
    private long writtenOffPaise;

    Operator(Http api, SplittableRandom random) {
        this.api = api;
        this.random = random;
    }

    /** Works on everything that is open now. */
    void workOnCases() {
        JsonNode cases = call("GET", "/v1/review-cases?status=open", "-", "").body();
        for (JsonNode one : cases.get("items")) {
            work(one);
        }
    }

    private void work(JsonNode one) {
        String reasons = one.get("reasons").toString();
        if (reasons.contains("MONEY_AT_RISK")) {
            if (random.nextInt(4) != 0 && act(one, "RECOVER")) {
                return;
            }
            if (act(one, "WRITE_OFF")) {
                writtenOffPaise += one.get("openPaise").longValue();
            }
        } else if (reasons.contains("MONEY_OWED")) {
            act(one, "PAY_CUSTOMER");
        } else {
            puzzles.put(one.get("id").toString(), one.toString());
        }
    }

    private boolean act(JsonNode one, String action) {
        String id = one.get("id").toString();
        Reply reply = call("POST", "/v1/review-cases/" + id + "/resolutions", action + "-" + id, """
                {"action": "%s", "amountPaise": %s, "note": "system test"}
                """.formatted(
                        action, one.get("openPaise")));
        // The customer may have spent the money already.
        if (reply.status() != CONFLICT) {
            closed++;
        }
        return reply.status() != CONFLICT;
    }

    private Reply call(String method, String path, String key, String body) {
        try {
            Reply reply = api.call(
                    method,
                    path,
                    Map.of("Authorization", "Bearer " + Customers.OPERATOR_KEY, "Idempotency-Key", key),
                    body);
            if (reply.status() >= 300 && reply.status() != CONFLICT) {
                throw new AssertionError(method + " " + path + " gave " + reply);
            }
            return reply;
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(method + " " + path, e);
        }
    }

    /** Cases that no action can close. With all files loaded, there should be none. */
    Collection<String> puzzles() {
        return puzzles.values();
    }

    int closed() {
        return closed;
    }

    long writtenOffPaise() {
        return writtenOffPaise;
    }
}
