package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.core.Status;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the table {@code payout}.
 *
 * @param status a copy of the last evaluation, for fast reads
 */
public record StoredPayout(
        UUID id,
        String clientId,
        String idempotencyKey,
        RequestHash requestHash,
        UUID accountId,
        String bankCode,
        Money amount,
        String beneficiaryToken,
        Status status,
        boolean provisional,
        Instant refundDeadline,
        Instant createdAt) {}
