package io.github.airajena.nirnay.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.messaging.testing.Infrastructure;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MessagingMetricsTest {

    /** Nobody can set the clock of a test machine wrong, so the service gets a wrong one. */
    @ParameterizedTest
    @ValueSource(ints = {-7, 0, 7})
    void noticesAClockThatIsWrong(int seconds) {
        Clock clock = Clock.offset(Clock.systemUTC(), Duration.ofSeconds(seconds));
        var registry = new SimpleMeterRegistry();
        Outbox emptyOutbox = new Outbox(Infrastructure.OWNER, new MessageCodec()) {
            @Override
            public Duration delay(Instant now) {
                return Duration.ofSeconds(90);
            }
        };
        MessagingMetrics metrics = new MessagingMetrics(emptyOutbox, Infrastructure.OWNER, registry, clock);

        metrics.measure();

        assertThat(registry.get("nirnay.clock.difference.seconds").gauge().value())
                .isBetween(Math.abs(seconds) - 0.5, Math.abs(seconds) + 0.5);
        assertThat(registry.get("nirnay.outbox.oldest.seconds").gauge().value()).isEqualTo(90);
    }
}
