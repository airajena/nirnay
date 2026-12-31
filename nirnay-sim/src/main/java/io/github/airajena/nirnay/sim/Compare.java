package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.SimulatedWorld.Result;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Faults;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.jspecify.annotations.Nullable;

/** Experiments E1 and E2 (docs/09): every design gets the same payouts, banks and faults. */
final class Compare {

    private static final Money AMOUNT = SimulatedWorld.AMOUNT;

    enum Contender {
        RETRY("Retry") {
            @Override
            Design create(BankType bank, int payout, Design.World world) {
                return new Retry(payout, AMOUNT, world);
            }
        },
        REFUND_ON_TIMEOUT("Refund on timeout") {
            @Override
            Design create(BankType bank, int payout, Design.World world) {
                return new RefundOnTimeout(payout, AMOUNT, world);
            }
        },
        ASK_AND_RESEND("Ask and resend") {
            @Override
            Design create(BankType bank, int payout, Design.World world) {
                return new AskAndResend(payout, AMOUNT, world);
            }
        },
        HOLD_AND_WAIT("Hold and wait") {
            @Override
            Design create(BankType bank, int payout, Design.World world) {
                return new Nirnay(payout, AMOUNT, Nirnay.Bank.holdAndWait(bank), world);
            }
        },
        NIRNAY("**Nirnay**") {
            @Override
            Design create(BankType bank, int payout, Design.World world) {
                return new Nirnay(payout, AMOUNT, Nirnay.Bank.of(bank, RiskLimit.unlimited()), world);
            }
        };

        private final String label;

        Contender(String label) {
            this.label = label;
        }

        abstract Design create(BankType bank, int payout, Design.World world);
    }

    /** One line of the table. */
    record Score(
            int payouts,
            long paidTwice,
            long booksWrong,
            long completed,
            List<Duration> timesUntilCertain,
            long neverCertain,
            long lateForCustomer,
            long refundedThenPaid) {

        /** Empty text if this part of the payouts never became certain. */
        String percentile(double part) {
            int index = (int) Math.ceil(part * payouts) - 1;
            return index < timesUntilCertain.size() ? readable(timesUntilCertain.get(index)) : "never";
        }

        private static String readable(Duration time) {
            double seconds = time.toMillis() / 1000.0;
            if (seconds < 60) {
                return "%.1f s".formatted(seconds);
            }
            return seconds < 3600 ? "%.1f min".formatted(seconds / 60) : "%.1f h".formatted(seconds / 3600);
        }
    }

    private Compare() {}

    public static void main(String... args) {
        Options options = Options.parse(Set.of("--payouts", "--lying"), args);
        int payouts = options.number("--payouts", 25_000);
        Faults faults = options.has("--lying") ? Faults.LYING : Faults.UNRELIABLE;
        System.out.printf("%d payouts per design and bank, seeds 0 to %d%n%s%n%n", payouts, payouts - 1, faults);
        System.out.println(
                "| Bank | Design | Paid twice | Books differ from bank | Completed | Certain p50 | p90 | p99 | Never certain | Waiting after 30 h | Refunded, then paid |");
        System.out.println("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        for (BankType bank : BankType.values()) {
            for (Contender contender : Contender.values()) {
                Score score = score(contender, bank, faults, payouts);
                System.out.printf(
                        "| %s | %s | %,d | %,d | %.1f%% | %s | %s | %s | %,d | %,d | %,d |%n",
                        bank,
                        contender.label,
                        score.paidTwice(),
                        score.booksWrong(),
                        100.0 * score.completed() / payouts,
                        score.percentile(0.5),
                        score.percentile(0.9),
                        score.percentile(0.99),
                        score.neverCertain(),
                        score.lateForCustomer(),
                        score.refundedThenPaid());
            }
        }
    }

    /** Every payout gets a world of its own, so its number is its seed. */
    static Score score(Contender contender, BankType bank, Faults faults, int payouts) {
        List<Result<Design>> results = LongStream.range(0, payouts)
                .parallel()
                .mapToObj(seed -> SimulatedWorld.run(seed, bank, faults, 1, (SimulatedWorld.Maker<Design>)
                                (payout, world) -> contender.create(bank, payout, world))
                        .getFirst())
                .toList();
        Duration[] certain = results.stream()
                .map(result -> since(result, result.design().report().outcomeKnownAt()))
                .filter(time -> time.compareTo(NEVER) < 0)
                .toArray(Duration[]::new);
        Arrays.sort(certain);
        return new Score(
                payouts,
                results.stream().filter(result -> result.payments() > 1).count(),
                results.stream()
                        .filter(result -> !result.design().report().moved().equals(result.reallyMoved()))
                        .count(),
                results.stream()
                        .filter(result -> result.design().report().completed())
                        .count(),
                List.of(certain),
                payouts - certain.length,
                results.stream()
                        .filter(result -> since(result, result.design().report().customerServedAt())
                                        .compareTo(Nirnay.DEADLINE)
                                > 0)
                        .count(),
                results.stream()
                        .filter(result -> result.design().report().refundedInDoubt()
                                && result.reallyMoved().isPositive())
                        .count());
    }

    private static final Duration NEVER = Duration.ofSeconds(Long.MAX_VALUE);

    private static Duration since(Result<?> result, @Nullable Instant time) {
        return time == null ? NEVER : Duration.between(result.requestedAt(), time);
    }
}
