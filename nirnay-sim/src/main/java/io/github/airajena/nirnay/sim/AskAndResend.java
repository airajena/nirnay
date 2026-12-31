package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import java.time.Duration;
import java.util.List;

/** On silence, it asks the bank. If the bank has no record, it sends the same reference again. */
final class AskAndResend extends SimpleDesign {

    private static final List<Duration> PAUSES =
            List.of(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(5));
    private static final Duration LONGEST_PAUSE = Duration.ofMinutes(30);
    private static final int MOST_QUESTIONS = 12;

    AskAndResend(int payout, Money amount, World world) {
        super(payout, amount, world);
    }

    @Override
    protected void onSilence(Reference reference) {
        world.after(Duration.ofSeconds(10), () -> ask(reference, 0));
    }

    private void ask(Reference reference, int earlierQuestions) {
        if (earlierQuestions == MOST_QUESTIONS || !isStillWaitingFor(reference)) {
            return;
        }
        Duration pause = earlierQuestions < PAUSES.size() ? PAUSES.get(earlierQuestions) : LONGEST_PAUSE;
        world.after(pause, () -> ask(reference, earlierQuestions + 1));
        world.ask(
                reference, answer -> answer.ifPresentOrElse(said -> onAnswer(reference, said), () -> send(reference)));
    }
}
