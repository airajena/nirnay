package io.github.airajena.nirnay.sim;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.Checker.Violation;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Faults;
import java.util.List;
import java.util.function.Consumer;

/**
 * One seed at one bank: a few payouts that share a small risk limit, followed until nothing is left to happen.
 *
 * @param lyingBank whether the bank also gives wrong answers and pays wrong amounts
 */
record Trial(long seed, BankType bank, boolean lyingBank) {

    private static final int PAYOUTS = 3;
    private static final Money RISK_LIMIT = SimulatedWorld.AMOUNT;

    List<Violation> run() {
        return run(Judgement.SOUND, _ -> {});
    }

    List<Violation> run(Judgement judgement, Consumer<String> log) {
        Ledger ledger = new Ledger();
        var shared = new Nirnay.Bank(bank.profile(), new RiskLimit(RISK_LIMIT), ledger, judgement);
        var results = SimulatedWorld.run(
                seed,
                bank,
                lyingBank ? Faults.LYING : Faults.UNRELIABLE,
                PAYOUTS,
                (payout, world) -> new Nirnay(payout, SimulatedWorld.AMOUNT, shared, world),
                log);
        return Checker.check(results, ledger, SimulatedWorld.AMOUNT, RISK_LIMIT, !lyingBank);
    }

    /** How to see this run again. */
    String command() {
        return "./gradlew :nirnay-sim:simulate --args=\"--seed %d --bank %s%s\""
                .formatted(seed, bank, lyingBank ? " --lying" : "");
    }
}
