package io.github.airajena.nirnay.payouts.files;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where bank files come from.
 *
 * @param key can only read files, not move money
 * @param newestAgeDays the youngest day to ask for. One means yesterday, because the file of today cannot be complete
 * @param checkAgainEvery how often to look whether a bank has replaced a file
 * @param checkAgainFor how long after loading to do that
 * @param longestFile in bytes
 */
@ConfigurationProperties("nirnay.files")
public record FileSettings(
        URI bankUrl,
        String key,
        int newestAgeDays,
        Duration checkAgainEvery,
        Duration checkAgainFor,
        long longestFile) {

    private static final int SHORTEST_KEY = 32;

    public FileSettings {
        if (key.length() < SHORTEST_KEY) {
            throw new IllegalArgumentException("nirnay.files.key needs at least " + SHORTEST_KEY + " characters");
        }
    }

    /** Without the key. */
    @Override
    public String toString() {
        return "FileSettings[bankUrl=" + bankUrl + "]";
    }
}
