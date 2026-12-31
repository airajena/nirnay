package io.github.airajena.nirnay.payouts.api;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The header {@code Idempotency-Key}. */
final class IdempotencyKey {

    static final String HEADER = "Idempotency-Key";

    /** Printable ASCII, so that a key looks the same everywhere. */
    private static final Pattern VALID = Pattern.compile("[\\x21-\\x7E]{1,100}");

    private IdempotencyKey() {}

    static String check(@Nullable String key) {
        if (key == null || !VALID.matcher(key).matches()) {
            throw ApiException.invalid("The header Idempotency-Key needs 1 to 100 visible characters.");
        }
        return key;
    }
}
