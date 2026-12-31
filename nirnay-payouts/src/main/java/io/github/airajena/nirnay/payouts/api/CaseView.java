package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.ReviewCase;
import io.github.airajena.nirnay.payouts.ReviewCase.Subject;
import io.github.airajena.nirnay.payouts.StoredResolution;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A review case as an operator sees it.
 *
 * @param payoutId missing if the case belongs to a file row
 * @param openPaise above zero we may lose it, below zero it is not ours
 * @param resolutions what people did. Missing in lists
 */
record CaseView(
        long id,
        @Nullable UUID payoutId,
        @Nullable RowView fileRow,
        String bankCode,
        List<String> reasons,
        long openPaise,
        OffsetDateTime openedAt,
        @Nullable OffsetDateTime closedAt,
        @Nullable List<ResolutionView> resolutions) {

    record RowView(LocalDate fileDate, int rowNumber, String reference) {}

    record ResolutionView(
            OffsetDateTime at,
            StoredResolution.Action action,
            @Nullable Long amountPaise,
            @Nullable String note,
            String by) {}

    /** @param nextCursor missing on the last page */
    record Page(List<CaseView> items, @Nullable String nextCursor) {}

    static CaseView of(ReviewCase found, @Nullable List<StoredResolution> resolutions, ZoneId zone) {
        Instant closedAt = found.closedAt();
        return new CaseView(
                found.id(),
                found.subject() instanceof Subject.OfPayout payout ? payout.payoutId() : null,
                found.subject() instanceof Subject.OfRow row
                        ? new RowView(row.row().fileDate(), row.row().rowNumber(), row.reference())
                        : null,
                found.subject().bankCode(),
                found.reasons(),
                found.open().paise(),
                at(found.openedAt(), zone),
                closedAt == null ? null : at(closedAt, zone),
                resolutions == null
                        ? null
                        : resolutions.stream()
                                .map(resolution -> resolution(resolution, zone))
                                .toList());
    }

    private static ResolutionView resolution(StoredResolution resolution, ZoneId zone) {
        Money amount = resolution.amount();
        return new ResolutionView(
                at(resolution.resolvedAt(), zone),
                resolution.action(),
                amount == null ? null : amount.paise(),
                resolution.note(),
                resolution.resolvedBy());
    }

    private static OffsetDateTime at(Instant time, ZoneId zone) {
        return time.atZone(zone).toOffsetDateTime();
    }
}
