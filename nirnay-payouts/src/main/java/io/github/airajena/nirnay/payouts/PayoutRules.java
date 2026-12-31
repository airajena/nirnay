package io.github.airajena.nirnay.payouts;

import io.github.airajena.nirnay.core.Moment;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings that belong to us and not to a bank (docs/02 §4).
 *
 * @param refundDeadline how long after the request a customer should have an outcome
 * @param bankZone the time zone in which banks start a new daily file
 */
@ConfigurationProperties("nirnay.payouts")
public record PayoutRules(
        int maxAttempts, Duration refundDeadline, Duration lastAttemptBeforeDeadline, ZoneId bankZone) {

    Moment momentAt(Instant now, Instant deadline) {
        return new Moment(now.isBefore(deadline.minus(lastAttemptBeforeDeadline)), !now.isBefore(deadline));
    }
}
