package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.payouts.PayoutRules;
import io.github.airajena.nirnay.payouts.ReviewCase;
import io.github.airajena.nirnay.payouts.ReviewService;
import io.github.airajena.nirnay.payouts.ReviewService.Outcome;
import java.time.ZoneId;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Only for operators. */
@RestController
@RequestMapping("/v1/review-cases")
final class CaseController {

    private static final int PAGE = 50;

    private final ReviewService reviews;
    private final ZoneId zone;

    CaseController(ReviewService reviews, PayoutRules rules) {
        this.reviews = reviews;
        this.zone = rules.bankZone();
    }

    @GetMapping
    CaseView.Page list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(defaultValue = "open") String status,
            @RequestParam(defaultValue = "0") long cursor) {
        caller.mustBe(Caller.Role.OPERATOR);
        boolean open = switch (status) {
            case "open" -> true;
            case "closed" -> false;
            default -> throw ApiException.invalid("'status' has to be 'open' or 'closed'.");
        };
        // One more than we show tells whether there is another page.
        List<ReviewCase> found = reviews.list(open, cursor, PAGE + 1);
        List<ReviewCase> page = found.subList(0, Math.min(PAGE, found.size()));
        return new CaseView.Page(
                page.stream().map(item -> CaseView.of(item, null, zone)).toList(),
                found.size() > PAGE ? Long.toString(page.getLast().id()) : null);
    }

    @GetMapping("/{id}")
    CaseView one(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable long id) {
        caller.mustBe(Caller.Role.OPERATOR);
        return reviews.find(id).map(this::withResolutions).orElseThrow(() -> ApiException.notFound("case"));
    }

    @PostMapping("/{id}/resolutions")
    CaseView resolve(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable long id,
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) @Nullable String idempotencyKey,
            @RequestBody ResolutionRequest request) {
        caller.mustBe(Caller.Role.OPERATOR);
        return switch (reviews.resolve(request.toOrder(id, idempotencyKey, caller.name()))) {
            case Outcome.Done(ReviewCase now) -> withResolutions(now);
            case Outcome.UnknownCase() -> throw ApiException.notFound("case");
            case Outcome.KeyReused() ->
                throw new ApiException(
                        ErrorCode.IDEMPOTENCY_KEY_REUSED, "This Idempotency-Key was used for a different request.");
            case Outcome.NotAllowedNow(String why) -> throw new ApiException(ErrorCode.NOT_ALLOWED_NOW, why);
        };
    }

    private CaseView withResolutions(ReviewCase found) {
        return CaseView.of(found, reviews.resolutionsOf(found.id()), zone);
    }
}
