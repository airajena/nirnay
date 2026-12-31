package io.github.airajena.nirnay.sim.bank;

import java.time.Duration;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Chance that can be repeated.
 *
 * <p>Every question gets its own dice, derived from the seed and from what is being asked. So the first attempt of a
 * payout has the same fate in every design, no matter what else a design does. Without this, designs would be compared
 * under different faults.
 */
public final class Dice {

    private static final RandomGeneratorFactory<RandomGenerator> ALGORITHM =
            RandomGeneratorFactory.of("L64X128MixRandom");

    private final RandomGenerator random;

    private Dice(long seed) {
        this.random = ALGORITHM.create(seed);
    }

    public static Dice of(long seed, String question, long... details) {
        long mixed = mix(seed);
        for (int i = 0; i < question.length(); i++) {
            mixed = mix(mixed + question.charAt(i));
        }
        for (long detail : details) {
            mixed = mix(mixed + detail);
        }
        return new Dice(mixed);
    }

    public boolean chance(double probability) {
        return random.nextDouble() < probability;
    }

    public Duration between(Duration from, Duration to) {
        return Duration.ofMillis(random.nextLong(from.toMillis(), to.toMillis()));
    }

    public Duration upTo(Duration limit) {
        return between(Duration.ZERO, limit);
    }

    /** A whole number from 0 up to, but not including, the limit. */
    public int below(int limit) {
        return random.nextInt(limit);
    }

    /** A number from 0 to 1, for choices with several outcomes. */
    public double roll() {
        return random.nextDouble();
    }

    /** The mixing step of SplitMix64. Neighbouring numbers give unrelated results. */
    private static long mix(long value) {
        long z = value + 0x9e3779b97f4a7c15L;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
