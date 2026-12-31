package io.github.airajena.nirnay.sim.bank;

import java.time.Duration;
import java.util.Optional;
import java.util.stream.DoubleStream;

/**
 * How often things go wrong, as probabilities from 0 to 1 (docs/10 §3 and §4). All of them are invented, and far worse
 * than in reality: rare trouble has to be common in a test, or the test finds nothing.
 *
 * @param crashBeforeCall our gateway dies after the claim, so nothing is sent
 * @param tooLateToSend the gateway gets the command after its expiry, and proves that nothing was sent
 * @param lost the request never arrives
 * @param wanders the request arrives up to six hours late
 * @param paid the bank pays
 * @param refused the bank refuses for good. What is left of 1 is declined
 * @param answered the direct answer reaches us
 * @param returned a payment comes back on the next day
 * @param checkFails a status check gets no answer
 * @param cutOffFile a file arrives incomplete first, and complete two hours later
 * @param deliveredTwice a message or file reaches us a second time, up to an hour later
 * @param saysNoButPaid the bank reports a payment as declined
 * @param saysYesButDidNot the bank reports a declined payment as paid
 * @param wrongAmount the bank pays one rupee more or less
 */
public record Faults(
        double crashBeforeCall,
        double tooLateToSend,
        double lost,
        double wanders,
        double paid,
        double refused,
        double answered,
        double returned,
        double checkFails,
        double cutOffFile,
        double deliveredTwice,
        double saysNoButPaid,
        double saysYesButDidNot,
        double wrongAmount) {

    public Faults {
        DoubleStream.of(
                        crashBeforeCall,
                        tooLateToSend,
                        lost,
                        wanders,
                        paid,
                        refused,
                        answered,
                        returned,
                        checkFails,
                        cutOffFile,
                        deliveredTwice,
                        saysNoButPaid,
                        saysYesButDidNot,
                        wrongAmount,
                        crashBeforeCall + tooLateToSend + lost + wanders,
                        paid + refused)
                .filter(probability -> !(probability >= 0 && probability <= 1))
                .findAny()
                .ifPresent(wrong -> {
                    throw new IllegalArgumentException("not a probability: " + wrong);
                });
    }

    /** Nothing goes wrong, and the bank pays everything. */
    public static final Faults NONE = new Faults(0, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0, 0);

    /** The bank is unreliable, but it follows its profile. */
    public static final Faults UNRELIABLE =
            new Faults(0.03, 0.01, 0.07, 0.13, 0.75, 0.05, 0.60, 0.08, 0.30, 0.10, 0.10, 0, 0, 0);

    /** The bank also gives wrong answers and pays wrong amounts (experiment E2). */
    public static final Faults LYING =
            new Faults(0.03, 0.01, 0.07, 0.13, 0.75, 0.05, 0.60, 0.08, 0.30, 0.10, 0.10, 0.02, 0.02, 0.02);

    public Faults withDeliveredTwice(double probability) {
        return new Faults(
                crashBeforeCall,
                tooLateToSend,
                lost,
                wanders,
                paid,
                refused,
                answered,
                returned,
                checkFails,
                cutOffFile,
                probability,
                saysNoButPaid,
                saysYesButDidNot,
                wrongAmount);
    }

    /**
     * How long a request travels. Empty if it gets lost.
     *
     * @param roll a number from 0 to 1 that decides between lost, late and on time
     */
    public Optional<Duration> travelTime(double roll, Dice dice) {
        if (roll < lost) {
            return Optional.empty();
        }
        return Optional.of(
                roll - lost < wanders
                        ? dice.between(Duration.ofSeconds(30), BankType.MAX_WANDER.minusMinutes(5))
                        : dice.between(Duration.ofMillis(50), Duration.ofSeconds(3)));
    }
}
