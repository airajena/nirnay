package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Moment;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings that belong to us and not to a bank (docs/02 §4).
 *
 * @param refundDeadline how long after the request a customer should have an outcome
 * @param pausesAfterNotSent how long to wait before attempt 2, 3 and so on if nothing was sent. The bank is probably in
 *     trouble then
 * @param bankZone the time zone in which banks start a new daily file
 */
@ConfigurationProperties("nirnay.payouts")
public record PayoutRules(
        int maxAttempts,
        Duration refundDeadline,
        Duration lastAttemptBeforeDeadline,
        List<Duration> pausesAfterNotSent,
        ZoneId bankZone) {

    public PayoutRules {
        pausesAfterNotSent = List.copyOf(pausesAfterNotSent);
        if (pausesAfterNotSent.size() < maxAttempts - 1) {
            throw new IllegalArgumentException("every attempt after the first needs a pause");
        }
    }

    Moment momentAt(Instant now, Instant deadline) {
        return new Moment(now.isBefore(deadline.minus(lastAttemptBeforeDeadline)), !now.isBefore(deadline));
    }
}
