package io.github.airajena.nirnay.sim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchedulerTest {

    private static final Instant START = Instant.parse("2027-01-10T00:00:00Z");

    private final Scheduler scheduler = new Scheduler(START);
    private final List<String> happened = new ArrayList<>();

    @Test
    void jumpsFromEventToEvent() {
        scheduler.after(Duration.ofHours(2), () -> happened.add("second at " + scheduler.now()));
        scheduler.after(Duration.ofHours(1), () -> {
            happened.add("first at " + scheduler.now());
            scheduler.after(Duration.ofHours(5), () -> happened.add("third at " + scheduler.now()));
        });

        scheduler.runUntilNothingIsLeft();

        assertThat(happened)
                .containsExactly(
                        "first at 2027-01-10T01:00:00Z",
                        "second at 2027-01-10T02:00:00Z",
                        "third at 2027-01-10T06:00:00Z");
    }

    @Test
    void keepsThePlannedOrderAtTheSameInstant() {
        for (String name : List.of("a", "b", "c", "d")) {
            scheduler.at(START, () -> happened.add(name));
        }

        scheduler.runUntilNothingIsLeft();

        assertThat(happened).containsExactly("a", "b", "c", "d");
    }

    @Test
    void refusesThePast() {
        assertThatIllegalArgumentException().isThrownBy(() -> scheduler.at(START.minusSeconds(1), () -> {}));
    }
}
