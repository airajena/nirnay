package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.sim.bank.Dice;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** All simulated banks. They live in memory: the answer key is gone after a restart, and so are the payments. */
@Component
class Banks {

    private final Map<String, Bank> byCode = new TreeMap<>();

    Banks(BankSettings settings, BankClock clock, Callbacks callbacks) {
        settings.banks().forEach((code, account) -> {
            byCode.put(code, new Bank(code, account.type(), settings.seed(), clock, (reference, answer) -> {
                double again = bank(code).faults().deliveredTwice();
                Dice dice = Dice.of(settings.seed(), code + " again " + reference);
                callbacks.send(code, account.callbackSecret(), reference, answer, dice.chance(again) ? 2 : 1);
            }));
        });
    }

    Bank bank(String code) {
        Bank bank = byCode.get(code);
        if (bank == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such bank");
        }
        return bank;
    }
}
