package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.BankProfile.FileRange;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the table {@code attempt}.
 *
 * @param number counts from 1
 * @param listedIn the files that could list it, according to the profile version it was created with
 */
public record StoredAttempt(
        UUID id,
        UUID payoutId,
        int number,
        String bankCode,
        int profileVersion,
        String bankReference,
        Instant sendBefore,
        FileRange listedIn,
        Instant createdAt) {}
