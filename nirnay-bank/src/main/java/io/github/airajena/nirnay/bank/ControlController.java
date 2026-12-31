package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.BankType;
import io.github.airajena.nirnay.sim.bank.Faults;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** For tests and demonstrations. No real bank has this. */
@RestController
@RequestMapping("/control")
class ControlController {

    record State(LocalDate businessDate, int planned) {}

    record BankState(BankType type, Bank.Mode mode, Faults faults) {}

    record ModeChange(Bank.Mode mode) {}

    /** @param callsPerSecond zero for no limit */
    record CapacityChange(int callsPerSecond) {}

    /** @param amountPaise below zero if money comes back to us */
    record Movement(String reference, long amountPaise) {}

    private final Banks banks;
    private final BankClock clock;

    ControlController(Banks banks, BankClock clock) {
        this.banks = banks;
        this.clock = clock;
    }

    @GetMapping
    State state() {
        return new State(clock.businessDate(), clock.planned());
    }

    /** Ends the business day of all banks. The file of that day is ready some hours later, in bank time. */
    @PostMapping("/close-day")
    State closeDay() {
        clock.closeDay();
        return state();
    }

    @GetMapping("/banks/{code}")
    BankState bank(@PathVariable String code) {
        Bank bank = banks.bank(code);
        return new BankState(bank.type(), bank.mode(), bank.faults());
    }

    @PutMapping("/banks/{code}/faults")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changeFaults(@PathVariable String code, @RequestBody Faults faults) {
        banks.bank(code).changeFaults(faults);
    }

    @PutMapping("/banks/{code}/mode")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changeMode(@PathVariable String code, @RequestBody ModeChange change) {
        if (change.mode() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "mode is missing");
        }
        banks.bank(code).changeMode(change.mode());
    }

    @PutMapping("/banks/{code}/capacity")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changeCapacity(@PathVariable String code, @RequestBody CapacityChange change) {
        if (change.callsPerSecond() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a capacity cannot be negative");
        }
        banks.bank(code).changeCapacity(change.callsPerSecond() == 0 ? Bank.UNLIMITED : change.callsPerSecond());
    }

    /** The answer key: every rupee that really moved. */
    @GetMapping("/banks/{code}/movements")
    List<Movement> movements(@PathVariable String code) {
        return banks.bank(code).movements().stream()
                .map(movement ->
                        new Movement(movement.reference(), movement.amount().paise()))
                .toList();
    }

    /** Whether anybody was asked or paid more often than allowed. */
    @GetMapping("/banks/{code}/calls")
    List<Bank.Calls> calls(@PathVariable String code) {
        return banks.bank(code).calls();
    }

    /** Adds a row to a daily file, such as a fee. A file that was already read changes too. */
    @PostMapping("/banks/{code}/files/{date}/rows")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void addRow(@PathVariable String code, @PathVariable LocalDate date, @RequestBody Movement movement) {
        if (movement.reference() == null
                || !BankController.REFERENCE.matcher(movement.reference()).matches()
                || movement.amountPaise() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reference or amount is wrong");
        }
        banks.bank(code).book(movement.reference(), Money.ofPaise(movement.amountPaise()), date);
    }
}
