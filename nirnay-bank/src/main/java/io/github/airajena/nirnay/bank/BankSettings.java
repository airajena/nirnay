package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.sim.bank.BankType;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings that do not change while the service runs. Faults do, see {@link ControlController}.
 *
 * @param seed decides all chance. The same references then have the same fate
 * @param speed how many seconds pass at the bank in one of ours
 * @param hangFor how long a hanging call keeps its connection
 * @param paymentKey allows payments and status checks
 * @param fileKey allows only reading files
 */
@ConfigurationProperties("nirnay.bank")
record BankSettings(
        long seed,
        int speed,
        Duration hangFor,
        URI callbackUrl,
        String paymentKey,
        String fileKey,
        Map<String, Account> banks) {

    /** One simulated bank. */
    record Account(BankType type, String callbackSecret) {
        Account {
            requireSecret("callback-secret", callbackSecret);
        }

        @Override
        public String toString() {
            return "Account[type=" + type + "]";
        }
    }

    private static final int SHORTEST_SECRET = 32;

    BankSettings {
        if (speed < 1) {
            throw new IllegalArgumentException("time cannot stand still: speed " + speed);
        }
        requireSecret("payment-key", paymentKey);
        requireSecret("file-key", fileKey);
        banks = Map.copyOf(banks);
    }

    private static void requireSecret(String name, String value) {
        if (value.length() < SHORTEST_SECRET) {
            throw new IllegalArgumentException(
                    "nirnay.bank." + name + " needs at least " + SHORTEST_SECRET + " characters");
        }
    }

    /** Without the secrets. */
    @Override
    public String toString() {
        return "BankSettings[seed=" + seed + ", speed=" + speed + ", banks=" + banks + "]";
    }
}
