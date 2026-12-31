package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.payouts.ExplanationService;
import io.github.airajena.nirnay.payouts.PayoutRules;
import io.github.airajena.nirnay.payouts.PayoutService;
import io.github.airajena.nirnay.payouts.PayoutService.Outcome;
import io.github.airajena.nirnay.payouts.StoredPayout;
import java.net.URI;
import java.time.ZoneId;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/payouts")
final class PayoutController {

    private final PayoutService payouts;
    private final ExplanationService explanations;
    private final ZoneId zone;

    PayoutController(PayoutService payouts, ExplanationService explanations, PayoutRules rules) {
        this.payouts = payouts;
        this.explanations = explanations;
        this.zone = rules.bankZone();
    }

    @PostMapping
    ResponseEntity<PayoutView> request(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) @Nullable String idempotencyKey,
            @RequestBody PayoutRequest request) {
        caller.mustBe(Caller.Role.CLIENT);
        return switch (payouts.request(request.toOrder(caller.name(), idempotencyKey))) {
            case Outcome.Accepted(StoredPayout payout) ->
                ResponseEntity.accepted()
                        .location(URI.create("/v1/payouts/" + payout.id()))
                        .body(PayoutView.of(payout, zone));
            case Outcome.UnknownAccount() -> throw ApiException.notFound("account");
            case Outcome.UnknownBank() -> throw ApiException.invalid("'bankCode' names no bank we work with.");
            case Outcome.KeyReused() ->
                throw new ApiException(
                        ErrorCode.IDEMPOTENCY_KEY_REUSED, "This Idempotency-Key was used for a different request.");
        };
    }

    @GetMapping("/{id}")
    PayoutView status(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        caller.mustBe(Caller.Role.CLIENT);
        return payouts.find(id)
                .filter(payout -> mayRead(caller, payout))
                .map(payout -> PayoutView.of(payout, zone))
                .orElseThrow(() -> ApiException.notFound("payout"));
    }

    @GetMapping("/{id}/explanation")
    ExplanationView explanation(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id) {
        return explanations
                .explain(id)
                .filter(explanation -> mayRead(caller, explanation.payout()))
                .map(explanation -> ExplanationView.of(explanation, caller.isOperator(), zone))
                .orElseThrow(() -> ApiException.notFound("payout"));
    }

    private static boolean mayRead(Caller caller, StoredPayout payout) {
        return caller.isOperator() || payout.clientId().equals(caller.name());
    }
}
