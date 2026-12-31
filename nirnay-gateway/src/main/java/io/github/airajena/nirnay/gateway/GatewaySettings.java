package io.github.airajena.nirnay.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the gateway.
 *
 * @param paymentKey the key that moves money
 * @param callTimeout for the whole call, including the last byte of the answer
 * @param callbackMaxAge how far the time of a callback may be away from ours
 * @param callsPerBank how many calls of one kind may be open at one bank
 * @param checksAfter when to ask about an attempt, counted from sending it
 * @param callbackSecrets one per bank. The banks named here are the ones we talk to
 */
@ConfigurationProperties("nirnay.gateway")
record GatewaySettings(
        URI bankUrl,
        String paymentKey,
        Duration callTimeout,
        Duration callbackMaxAge,
        int callsPerBank,
        List<Duration> checksAfter,
        Map<String, String> callbackSecrets) {

    private static final int SHORTEST_SECRET = 32;
    private static final int MOST_CHECKS = 3;

    GatewaySettings {
        requireSecret("payment-key", paymentKey);
        callbackSecrets.forEach((bank, secret) -> requireSecret("callback-secrets." + bank, secret));
        callbackSecrets = Map.copyOf(callbackSecrets);
        checksAfter = List.copyOf(checksAfter);
        if (checksAfter.size() > MOST_CHECKS) {
            throw new IllegalArgumentException("at most " + MOST_CHECKS + " status checks per attempt are allowed");
        }
        for (int i = 1; i < checksAfter.size(); i++) {
            if (checksAfter.get(i).compareTo(checksAfter.get(i - 1)) <= 0) {
                throw new IllegalArgumentException("each status check has to be later than the one before");
            }
        }
    }

    private static void requireSecret(String name, String value) {
        if (value.length() < SHORTEST_SECRET) {
            throw new IllegalArgumentException(
                    "nirnay.gateway." + name + " needs at least " + SHORTEST_SECRET + " characters");
        }
    }

    /** Without the secrets. */
    @Override
    public String toString() {
        return "GatewaySettings[bankUrl=" + bankUrl + ", banks=" + callbackSecrets.keySet() + "]";
    }
}
