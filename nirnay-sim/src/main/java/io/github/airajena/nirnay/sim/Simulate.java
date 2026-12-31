package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.sim.Checker.Violation;
import io.github.airajena.nirnay.sim.bank.BankType;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/** Checks the guarantees over many seeds, or shows one run event by event. */
final class Simulate {

    private static final int MOST_FAILURES_SHOWN = 10;

    private record Failure(Trial trial, List<Violation> violations) {}

    private Simulate() {}

    public static void main(String... args) {
        Options options = Options.parse(Set.of("--seeds", "--seed", "--bank", "--lying"), args);
        boolean passed = options.has("--seed") ? showOne(options) : checkMany(options.number("--seeds", 100_000));
        if (!passed) {
            throw new IllegalStateException("a guarantee is broken, see above");
        }
    }

    /** All trials of one seed: every bank, honest and lying. */
    static Stream<Trial> trialsOf(long seed) {
        return Stream.of(BankType.values())
                .flatMap(bank -> Stream.of(new Trial(seed, bank, false), new Trial(seed, bank, true)));
    }

    private static boolean showOne(Options options) {
        Trial trial = new Trial(
                options.number("--seed", 0), BankType.valueOf(options.text("--bank", "C")), options.has("--lying"));
        System.out.println(trial);
        List<Violation> violations = trial.run(Judgement.SOUND, System.out::println);
        violations.forEach(System.out::println);
        System.out.println(violations.isEmpty() ? "All guarantees hold." : "Broken.");
        return violations.isEmpty();
    }

    private static boolean checkMany(int seeds) {
        long start = System.nanoTime();
        List<Failure> failures = LongStream.range(0, seeds)
                .parallel()
                .boxed()
                .flatMap(Simulate::trialsOf)
                .map(trial -> new Failure(trial, trial.run()))
                .filter(failure -> !failure.violations().isEmpty())
                .toList();
        for (Failure failure : failures.subList(0, Math.min(MOST_FAILURES_SHOWN, failures.size()))) {
            System.out.println(failure.trial().command());
            failure.violations().forEach(violation -> System.out.println("  " + violation));
        }
        System.out.printf(
                "%d seeds, %d runs, %d failed, %.0f s%n",
                seeds, seeds * trialsOf(0).count(), failures.size(), (System.nanoTime() - start) / 1e9);
        return failures.isEmpty();
    }
}
