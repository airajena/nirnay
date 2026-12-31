package io.github.airajena.nirnay.payouts.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The table {@code api_key}. It has only hashes, so a stolen copy of the database opens nothing. A plain SHA-256 is
 * enough, because a key has 256 random bits and cannot be guessed like a password.
 */
@Repository
class ApiKeys {

    private static final int KEY_BYTES = 32;

    private final JdbcClient jdbc;

    ApiKeys(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Caller> callerWith(String key) {
        return jdbc.sql("SELECT owner, role FROM api_key WHERE key_sha256 = :hash")
                .param("hash", hash(key))
                .query((row, _) -> new Caller(row.getString("owner"), Caller.Role.valueOf(row.getString("role"))))
                .optional();
    }

    static String newKey() {
        byte[] random = new byte[KEY_BYTES];
        new SecureRandom().nextBytes(random);
        return "nir_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    static byte[] hash(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK has SHA-256", e);
        }
    }
}
