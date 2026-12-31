package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.ReviewService.Order;
import io.github.airajena.nirnay.payouts.StoredResolution.Action;
import org.jspecify.annotations.Nullable;

/** The body of {@code POST /v1/review-cases/{id}/resolutions}. */
record ResolutionRequest(
        @Nullable Action action,
        @Nullable Long amountPaise,
        @Nullable String note) {

    private static final int LONGEST_NOTE = 500;

    Order toOrder(long caseId, @Nullable String idempotencyKey, String operator) {
        String key = IdempotencyKey.check(idempotencyKey);
        if (action == null) {
            throw ApiException.invalid("'action' is required.");
        }
        if (action.needsAmount() ? amountPaise == null || amountPaise <= 0 : amountPaise != null) {
            throw ApiException.invalid(
                    action.needsAmount()
                            ? "'amountPaise' has to be a whole number above zero."
                            : "'amountPaise' does not belong to this action.");
        }
        if (note != null && (note.isBlank() || note.length() > LONGEST_NOTE)) {
            throw ApiException.invalid("'note' needs 1 to " + LONGEST_NOTE + " characters.");
        }
        return new Order(caseId, key, action, amountPaise == null ? null : Money.ofPaise(amountPaise), note, operator);
    }
}
