package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.sim.bank.Dice;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** Decides which payments to ask the bank about in which second. Payments are numbers, times are seconds. */
abstract class CheckPlan {

    private static final int FAILURES_UNTIL_DOWN = 5;
    private static final int PAUSE_BETWEEN_PROBES = 30;

    private final Map<Integer, List<Integer>> dueAt = new HashMap<>();
    private int failuresInARow;
    private int nextProbeAt;

    protected final int[] sentAt;
    protected final int[] checks;

    private CheckPlan(int[] sentAt, int firstCheckAfter) {
        this.sentAt = sentAt;
        this.checks = new int[sentAt.length];
        for (int payment = 0; payment < sentAt.length; payment++) {
            plan(payment, sentAt[payment] + firstCheckAfter);
        }
    }

    /** Returns the payments to ask about now, and counts the checks. */
    final List<Integer> choose(int second) {
        List<Integer> due = dueAt.remove(second);
        List<Integer> chosen = select(due == null ? List.of() : due, second);
        chosen.forEach(payment -> checks[payment]++);
        return chosen;
    }

    final void answered() {
        failuresInARow = 0;
    }

    final void failed(int payment, int second) {
        failuresInARow++;
        planNext(payment, second);
    }

    final int checksOf(int payment) {
        return checks[payment];
    }

    protected List<Integer> select(List<Integer> due, int second) {
        return due;
    }

    /** Plans the check after a failed one, if there should be any. */
    protected abstract void planNext(int payment, int second);

    protected final void plan(int payment, int second) {
        dueAt.computeIfAbsent(second, _ -> new ArrayList<>()).add(payment);
    }

    protected final boolean isBankDown() {
        return failuresInARow >= FAILURES_UNTIL_DOWN;
    }

    /** Whether one request may find out if the bank is back. At most one every 30 seconds. */
    protected final boolean mayProbe(int second) {
        if (second < nextProbeAt) {
            return false;
        }
        nextProbeAt = second + PAUSE_BETWEEN_PROBES;
        return true;
    }

    /** Asks every 30 seconds until there is an answer. */
    static CheckPlan every30Seconds(int[] sentAt) {
        return new CheckPlan(sentAt, 30) {
            @Override
            protected void planNext(int payment, int second) {
                plan(payment, second + 30);
            }
        };
    }

    /** Waits longer after every failure, with a random part, so that the questions spread out. */
    static CheckPlan growingRandomDelays(int[] sentAt, Dice dice) {
        int[] pauses = {30, 60, 300, 1800};
        return new CheckPlan(sentAt, 10) {
            @Override
            protected void planNext(int payment, int second) {
                int pause = pauses[Math.min(checks[payment], pauses.length) - 1];
                plan(payment, second + randomly(pause, dice));
            }
        };
    }

    /** Stops while the bank is down, but every payment comes back at its own time, and nothing limits them together. */
    static CheckPlan circuitBreaker(int[] sentAt, Dice dice) {
        return new CheckPlan(sentAt, 90) {
            @Override
            protected List<Integer> select(List<Integer> due, int second) {
                if (!isBankDown()) {
                    return due;
                }
                int allowed = !due.isEmpty() && mayProbe(second) ? 1 : 0;
                due.subList(allowed, due.size()).forEach(payment -> planNext(payment, second));
                return List.copyOf(due.subList(0, allowed));
            }

            @Override
            protected void planNext(int payment, int second) {
                plan(payment, second + randomly(60, dice));
            }
        };
    }

    /** Asks three times, whatever happens to the bank. */
    static CheckPlan threeChecks(int[] sentAt) {
        int[] times = {90, 600, 6600};
        return new CheckPlan(sentAt, times[0]) {
            @Override
            protected void planNext(int payment, int second) {
                if (checks[payment] < times.length) {
                    plan(payment, Math.max(second + 1, sentAt[payment] + times[checks[payment]]));
                }
            }
        };
    }

    /**
     * Nirnay (design §12): three checks, one limit for everybody, and only probes while the bank is down. A payment with
     * more checks left goes first, then the one with the closest deadline. A probe is never a payment's last check.
     */
    static CheckPlan sharedLimit(int[] sentAt, int perSecond) {
        int[] times = {90, 600, 6600};
        return new CheckPlan(sentAt, times[0]) {
            private final PriorityQueue<Integer> waiting =
                    new PriorityQueue<>(Comparator.<Integer>comparingInt(payment -> checks[payment])
                            .thenComparingInt(payment -> sentAt[payment])
                            .thenComparingInt(payment -> payment));

            @Override
            protected List<Integer> select(List<Integer> due, int second) {
                waiting.addAll(due);
                List<Integer> chosen = new ArrayList<>();
                if (!isBankDown()) {
                    while (!waiting.isEmpty() && chosen.size() < perSecond) {
                        chosen.add(waiting.remove());
                    }
                    return chosen;
                }
                Integer next = waiting.peek();
                if (next != null && checks[next] < times.length - 1 && mayProbe(second)) {
                    chosen.add(waiting.remove());
                }
                return chosen;
            }

            @Override
            protected void planNext(int payment, int second) {
                if (checks[payment] < times.length) {
                    plan(payment, Math.max(second + 1, sentAt[payment] + times[checks[payment]]));
                }
            }
        };
    }

    /** Between half and one and a half of the pause. */
    private static int randomly(int pause, Dice dice) {
        return pause / 2 + dice.below(pause + 1);
    }
}
