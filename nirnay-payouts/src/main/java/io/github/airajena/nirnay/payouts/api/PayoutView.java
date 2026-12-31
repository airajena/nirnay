package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.core.Status;
import io.github.airajena.nirnay.payouts.StoredPayout;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

/** What a client sees of a payout. */
record PayoutView(UUID id, Status status, boolean provisional, long amountPaise, OffsetDateTime createdAt) {

    static PayoutView of(StoredPayout payout, ZoneId zone) {
        return new PayoutView(
                payout.id(),
                payout.status(),
                payout.provisional(),
                payout.amount().paise(),
                payout.createdAt().atZone(zone).toOffsetDateTime());
    }
}
