package io.github.airajena.nirnay.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * What we may conclude from the behaviour of one bank (design §7).
 *
 * @param honoursExpiry whether the bank rejects a request that arrives after its expiry time
 * @param sendValidFor how long after its creation an attempt may be sent
 * @param notFoundMargin how long after the expiry "not found" can be trusted. Covers different clocks and slow records
 * @param maxWander the longest time between the creation of an attempt and the moment the bank handles it
 */
public record BankProfile(boolean honoursExpiry, Duration sendValidFor, Duration notFoundMargin, Duration maxWander) {

    /** The first and the last daily file that could list an attempt. */
    public record FileRange(LocalDate from, LocalDate until) {}

    public BankProfile {
        if (!sendValidFor.isPositive() || notFoundMargin.isNegative() || maxWander.compareTo(sendValidFor) < 0) {
            throw new IllegalArgumentException(
                    "an attempt must be valid for some time and cannot arrive before it is sent");
        }
    }

    public Instant sendBefore(Instant createdAt) {
        return createdAt.plus(sendValidFor);
    }

    /**
     * Whether "not found" proves that the bank did not pay and never will (FR-23).
     *
     * @param askedAt when the question was sent, not when the answer came
     */
    public boolean provesNotFound(Instant sendBefore, Instant askedAt) {
        return honoursExpiry && askedAt.isAfter(sendBefore.plus(notFoundMargin));
    }

    /**
     * Returns the files that have to be loaded before an attempt can count as absent (FR-31).
     *
     * @param bankZone the time zone in which the bank starts a new file
     */
    public FileRange listedIn(Instant createdAt, ZoneId bankZone) {
        return new FileRange(
                LocalDate.ofInstant(createdAt, bankZone), LocalDate.ofInstant(createdAt.plus(maxWander), bankZone));
    }
}
