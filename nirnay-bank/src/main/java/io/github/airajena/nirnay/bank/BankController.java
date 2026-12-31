package io.github.airajena.nirnay.bank;

import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.sim.bank.Answer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What a bank offers to its customers (docs/05 §2). */
@RestController
@RequestMapping("/banks/{code}")
class BankController {

    record PaymentRequest(String reference, long amountPaise, String beneficiary, Instant validUntil) {}

    record PaymentStatus(String reference, String status) {}

    /** A reference ends up in the daily file, so it must not contain a separator. */
    static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private final Banks banks;
    private final BankSettings settings;

    BankController(Banks banks, BankSettings settings) {
        this.banks = banks;
        this.settings = settings;
    }

    @PostMapping("/payments")
    ResponseEntity<Object> pay(@PathVariable String code, @RequestBody PaymentRequest request)
            throws InterruptedException {
        Bank bank = withRoom(code);
        if (request.reference() == null
                || !REFERENCE.matcher(request.reference()).matches()
                || request.amountPaise() <= 0
                || request.validUntil() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reference, amount or time is wrong");
        }
        Optional<Answer> answer = bank.pay(
                        request.reference(), Money.ofPaise(request.amountPaise()), request.validUntil())
                .completeOnTimeout(Optional.empty(), settings.hangFor().toMillis(), TimeUnit.MILLISECONDS)
                .join();
        return answer.isPresent()
                ? status(request.reference(), answer.get().name())
                : trouble(bank, request.reference());
    }

    @GetMapping("/payments/{reference}")
    ResponseEntity<Object> find(@PathVariable String code, @PathVariable String reference) throws InterruptedException {
        Bank bank = withRoom(code);
        if (bank.nextCheckFails(reference)) {
            return trouble(bank, reference);
        }
        return bank.find(reference)
                .map(answer -> status(reference, answer.name()))
                .orElseGet(() ->
                        ResponseEntity.status(HttpStatus.NOT_FOUND).body(new PaymentStatus(reference, "NOT_FOUND")));
    }

    @GetMapping(value = "/files/{date}", produces = "text/plain;charset=UTF-8")
    ResponseEntity<String> file(@PathVariable String code, @PathVariable LocalDate date) throws InterruptedException {
        return ResponseEntity.of(reachable(code).file(date));
    }

    private Bank withRoom(String code) throws InterruptedException {
        Bank bank = reachable(code);
        if (!bank.hasRoom()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "too many calls");
        }
        return bank;
    }

    private Bank reachable(String code) throws InterruptedException {
        Bank bank = banks.bank(code);
        if (bank.mode() == Bank.Mode.HANGING) {
            Thread.sleep(settings.hangFor());
        }
        if (bank.mode() != Bank.Mode.NORMAL) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "the bank is down");
        }
        return bank;
    }

    private static ResponseEntity<Object> status(String reference, String status) {
        return ResponseEntity.ok(new PaymentStatus(reference, status));
    }

    private ResponseEntity<Object> trouble(Bank bank, String reference) throws InterruptedException {
        return switch (bank.troubleFor(reference)) {
            case PENDING -> status(reference, "PENDING");
            case SERVER_ERROR -> ResponseEntity.internalServerError().build();
            case BROKEN_BODY ->
                ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(("{\"reference\":\"" + reference + "\",\"stat").getBytes(StandardCharsets.UTF_8));
            case HANG -> {
                Thread.sleep(settings.hangFor());
                yield ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
            }
        };
    }
}
