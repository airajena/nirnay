package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.sim.bank.Dice;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * Experiment E3 (docs/09): a bank is down for two hours while thousands of payments wait for an answer. What do all the
 * status checks do to it when it comes back?
 *
 * <p>Time runs in steps of one second. If more requests arrive than the bank can handle, a random part of them fails,
 * and that hits new payouts too.
 */
final class Outage {

    private static final int WATCHED_AFTER_RETURN = 1_800;
    private static final int END = 12 * 3_600;

    /** Payments lose their answer within the first ten minutes of the outage. */
    private static final int LOST_WITHIN = 600;

    record Setup(int payments, int outageSeconds, int bankPerSecond, int newPayoutsPerSecond, int checksPerSecond) {

        static final Setup DEFAULT = new Setup(20_000, 7_200, 100, 50, 40);

        Setup withOutageSeconds(int value) {
            return new Setup(payments, value, bankPerSecond, newPayoutsPerSecond, checksPerSecond);
        }

        Setup withBankPerSecond(int value) {
            return new Setup(payments, outageSeconds, value, newPayoutsPerSecond, checksPerSecond);
        }

        Setup withChecksPerSecond(int value) {
            return new Setup(payments, outageSeconds, bankPerSecond, newPayoutsPerSecond, value);
        }
    }

    enum Plan {
        EVERY_30_SECONDS("Every 30 seconds"),
        GROWING_DELAYS("Growing random delays"),
        CIRCUIT_BREAKER("Circuit breaker, no shared limit"),
        THREE_CHECKS("Three checks at fixed times"),
        FIXED_LIMIT("Nirnay with a fixed limit"),
        NIRNAY("**Nirnay**");

        private final String label;

        Plan(String label) {
            this.label = label;
        }

        private CheckPlan create(int[] sentAt, Setup setup, Dice dice) {
            return switch (this) {
                case EVERY_30_SECONDS -> CheckPlan.every30Seconds(sentAt);
                case GROWING_DELAYS -> CheckPlan.growingRandomDelays(sentAt, dice);
                case CIRCUIT_BREAKER -> CheckPlan.circuitBreaker(sentAt, dice);
                case THREE_CHECKS -> CheckPlan.threeChecks(sentAt);
                case FIXED_LIMIT -> CheckPlan.sharedLimit(sentAt, setup.checksPerSecond());
                case NIRNAY -> CheckPlan.followingLimit(sentAt, setup.checksPerSecond());
            };
        }
    }

    /**
     * @param newPayoutsFailed the part of the new payouts that failed in the first 30 minutes after the return
     * @param secondsUntil95 seconds after the return until 95% of the payments had an answer, or -1 if that never came
     */
    record Outcome(
            double checksPerPayment,
            int mostChecksOfOnePayment,
            int mostChecksInOneSecond,
            double newPayoutsFailed,
            int secondsUntil95,
            int neverAnswered) {}

    private Outage() {}

    public static void main(String... args) {
        long seed = Options.parse(Set.of("--seed"), args).number("--seed", 1);
        System.out.println(Setup.DEFAULT + ", seed " + seed + "\n");
        System.out.println(
                "| Plan | Checks per payment | Most for one payment | Most in one second after the return | New payouts failed | Time until 95 percent are answered | Never answered |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|");
        for (Plan plan : Plan.values()) {
            printRow(plan.label, run(plan, Setup.DEFAULT, seed));
        }
        List<Plan> rivals = List.of(Plan.GROWING_DELAYS, Plan.CIRCUIT_BREAKER, Plan.FIXED_LIMIT, Plan.NIRNAY);
        vary(
                "Shared limit per second",
                new int[] {10, 20, 40, 50, 60, 80},
                List.of(Plan.FIXED_LIMIT, Plan.NIRNAY),
                seed,
                Setup.DEFAULT::withChecksPerSecond);
        vary(
                "Bank handles per second",
                new int[] {60, 80, 100, 200, 400},
                rivals,
                seed,
                Setup.DEFAULT::withBankPerSecond);
        vary(
                "Outage in seconds",
                new int[] {600, 3_600, 7_200, 21_600},
                rivals,
                seed,
                Setup.DEFAULT::withOutageSeconds);
    }

    private static void vary(String what, int[] values, List<Plan> plans, long seed, IntFunction<Setup> setupFor) {
        System.out.printf(
                "%n| %s | Plan | Checks per payment | New payouts failed | Time until 95 percent are answered |%n",
                what);
        System.out.println("|---:|---|---:|---:|---:|");
        for (int value : values) {
            for (Plan plan : plans) {
                Outcome outcome = run(plan, setupFor.apply(value), seed);
                System.out.printf(
                        "| %d | %s | %.1f | %.1f%% | %s |%n",
                        value,
                        plan.label,
                        outcome.checksPerPayment(),
                        100 * outcome.newPayoutsFailed(),
                        minutes(outcome.secondsUntil95()));
            }
        }
    }

    private static void printRow(String label, Outcome outcome) {
        System.out.printf(
                "| %s | %.1f | %d | %,d | %.1f%% | %s | %,d |%n",
                label,
                outcome.checksPerPayment(),
                outcome.mostChecksOfOnePayment(),
                outcome.mostChecksInOneSecond(),
                100 * outcome.newPayoutsFailed(),
                minutes(outcome.secondsUntil95()),
                outcome.neverAnswered());
    }

    private static String minutes(int seconds) {
        return seconds < 0 ? "waits for the file" : "%.0f min".formatted(seconds / 60.0);
    }

    static Outcome run(Plan plan, Setup setup, long seed) {
        Dice bank = Dice.of(seed, "bank");
        CheckPlan checks = plan.create(lostAnswers(setup.payments(), seed), setup, Dice.of(seed, "plan"));
        int[] answeredAt = new int[setup.payments()];
        Arrays.fill(answeredAt, -1);
        int waiting = setup.payments();
        int mostInOneSecond = 0;
        int newPayoutsFailed = 0;
        int watchedUntil = setup.outageSeconds() + WATCHED_AFTER_RETURN;

        for (int second = 0; second < END && (waiting > 0 || second < watchedUntil); second++) {
            List<Integer> asked = checks.choose(second);
            boolean bankIsBack = second >= setup.outageSeconds();
            double works = 0;
            if (bankIsBack) {
                works = Math.min(1, (double) setup.bankPerSecond() / (asked.size() + setup.newPayoutsPerSecond()));
                mostInOneSecond = Math.max(mostInOneSecond, asked.size());
            }
            if (bankIsBack && second < watchedUntil) {
                for (int i = 0; i < setup.newPayoutsPerSecond(); i++) {
                    newPayoutsFailed += bank.chance(works) ? 0 : 1;
                }
            }
            for (int payment : asked) {
                if (bank.chance(works)) {
                    checks.answered();
                    answeredAt[payment] = second;
                    waiting--;
                } else {
                    checks.failed(payment, second);
                }
            }
        }
        return summarize(setup, checks, answeredAt, waiting, mostInOneSecond, newPayoutsFailed);
    }

    private static Outcome summarize(
            Setup setup, CheckPlan checks, int[] answeredAt, int waiting, int mostInOneSecond, int newPayoutsFailed) {
        long total = 0;
        int most = 0;
        for (int payment = 0; payment < setup.payments(); payment++) {
            total += checks.checksOf(payment);
            most = Math.max(most, checks.checksOf(payment));
        }
        int[] answers = Arrays.stream(answeredAt).filter(at -> at >= 0).sorted().toArray();
        int needed = (int) Math.ceil(0.95 * setup.payments());
        return new Outcome(
                (double) total / setup.payments(),
                most,
                mostInOneSecond,
                (double) newPayoutsFailed / (setup.newPayoutsPerSecond() * WATCHED_AFTER_RETURN),
                answers.length < needed ? -1 : answers[needed - 1] - setup.outageSeconds(),
                waiting);
    }

    private static int[] lostAnswers(int payments, long seed) {
        Dice dice = Dice.of(seed, "lost answers");
        int[] seconds = new int[payments];
        Arrays.setAll(seconds, _ -> dice.below(LOST_WITHIN));
        Arrays.sort(seconds);
        return seconds;
    }
}
