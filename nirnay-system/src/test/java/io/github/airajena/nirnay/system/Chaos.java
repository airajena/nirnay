package io.github.airajena.nirnay.system;

import java.time.Duration;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Kills copies and disturbs the network until it is closed. The seed decides what happens and when, but the services
 * have their own timing, so the same seed gives a similar run and not the same one.
 */
final class Chaos implements AutoCloseable {

    private final RunningSystem system;
    private final SplittableRandom random;
    private final Runnable whileDead;
    private final Thread thread;
    private volatile boolean stopping;
    private int kills;
    private int disturbances;

    /** @param whileDead runs after each kill and before the new start */
    Chaos(RunningSystem system, SplittableRandom random, Runnable whileDead) {
        this.system = system;
        this.whileDead = whileDead;
        this.random = random;
        this.thread = Thread.ofPlatform().name("chaos").daemon().start(this::run);
    }

    private void run() {
        try {
            while (!stopping) {
                Thread.sleep(random.nextLong(300, 1_500));
                int what = random.nextInt(100);
                if (what < 45) {
                    kill(List.of(any(system.services())));
                } else if (what < 55) {
                    kill(random.nextBoolean() ? system.payouts : system.gateways);
                } else if (what < 85) {
                    any(system.links).cut();
                    disturbances++;
                } else {
                    any(system.links).stall(Duration.ofMillis(random.nextLong(200, 3_000)));
                    disturbances++;
                }
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private void kill(List<Copy> copies) throws InterruptedException {
        copies.forEach(Copy::kill);
        kills += copies.size();
        Thread.sleep(random.nextLong(500));
        whileDead.run();
        copies.forEach(Copy::start);
    }

    private <T> T any(List<T> all) {
        return all.get(random.nextInt(all.size()));
    }

    /** Leaves every copy running, though not yet ready. */
    @Override
    public void close() {
        stopping = true;
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    int kills() {
        return kills;
    }

    int disturbances() {
        return disturbances;
    }
}
