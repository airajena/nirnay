package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.PayoutService.Order;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The body of {@code POST /v1/payouts}. Every field can be missing until it has been checked. */
record PayoutRequest(
        @Nullable UUID accountId,
        @Nullable Long amountPaise,
        @Nullable String bankCode,
        @Nullable String beneficiaryToken) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    /** Printable ASCII, so that a key looks the same everywhere. */
    private static final Pattern KEY = Pattern.compile("[\\x21-\\x7E]{1,100}");

    Order toOrder(String clientId, @Nullable String idempotencyKey) {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw ApiException.invalid("The header Idempotency-Key needs 1 to 100 visible characters.");
        }
        if (accountId == null) {
            throw ApiException.invalid("'accountId' is required.");
        }
        if (amountPaise == null || amountPaise <= 0) {
            throw ApiException.invalid("'amountPaise' has to be a whole number above zero.");
        }
        return new Order(
                clientId,
                idempotencyKey,
                accountId,
                Money.ofPaise(amountPaise),
                name("bankCode", bankCode),
                name("beneficiaryToken", beneficiaryToken));
    }

    private static String name(String field, @Nullable String value) {
        if (value == null || !NAME.matcher(value).matches()) {
            throw ApiException.invalid("'" + field + "' needs 1 to 64 letters, digits, '_' or '-'.");
        }
        return value;
    }
}
