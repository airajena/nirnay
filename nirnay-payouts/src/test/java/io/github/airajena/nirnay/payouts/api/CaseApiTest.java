package io.github.airajena.nirnay.payouts.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.airajena.nirnay.core.Account;
import io.github.airajena.nirnay.core.Fact.RowId;
import io.github.airajena.nirnay.core.Money;
import io.github.airajena.nirnay.payouts.FactKind;
import io.github.airajena.nirnay.payouts.ReviewService;
import io.github.airajena.nirnay.payouts.StoredFact;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** What operators see and do (FR-43). */
class CaseApiTest extends ApiTest {

    private static final LocalDate DAY = LocalDate.of(2027, 1, 10);

    @Autowired
    private ReviewService reviews;

    @Autowired
    private TransactionTemplate transaction;

    private final String bank = "BANK_" + UUID.randomUUID().toString().substring(0, 8);
    private Client client;
    private String clientKey;
    private String operatorKey;

    @BeforeEach
    void prepare() {
        client = newClient(AMOUNT);
        clientKey = newKey(client.name(), "CLIENT");
        operatorKey = newKey("asha", "OPERATOR");
        addBank(bank);
        setRiskLimit(bank, AMOUNT);
    }

    /** The story of milestone M8: sent, silence, refund at the deadline, listed in the file, recovered by a person. */
    @Test
    void fromSilenceToRecovery() {
        UUID payout = requestPayout();
        assertThat(balanceOf(client)).isEqualTo(Money.ZERO);

        facts.learn(
                StoredFact.message(attempt(payout), FactKind.TIMEOUT, StoredFact.Source.REPLY, "reply", Instant.now()));
        assertThat(statusOf(payout)).isEqualTo("PROCESSING");

        letTheDeadlinePass(payout);
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
        assertThat(openRisk(bank)).isEqualTo(AMOUNT);

        facts.learn(row(payout, FactKind.SETTLED, AMOUNT, 1));
        JsonNode explained = json(get(operatorKey, "/v1/payouts/" + payout + "/explanation"));
        assertThat(explained.at("/books/risk").asLong()).isEqualTo(AMOUNT.paise());
        assertThat(explained.at("/openCase/reasons/0").asString()).isEqualTo("MONEY_AT_RISK");
        assertThat(json(get(clientKey, "/v1/payouts/" + payout + "/explanation"))
                        .has("openCase"))
                .isFalse();
        long id = explained.at("/openCase/id").asLong();

        JsonNode half = json(resolve(id, "r1", "{'action': 'RECOVER', 'amountPaise': 150000, 'note': 'by phone'}"));
        assertThat(half.get("openPaise").asLong()).isEqualTo(250_000);
        assertThat(half.has("closedAt")).isFalse();
        JsonNode rest = json(resolve(id, "r2", "{'action': 'WRITE_OFF', 'amountPaise': 250000}"));

        assertThat(rest.get("openPaise").asLong()).isZero();
        assertThat(rest.has("closedAt")).isTrue();
        assertThat(rest.at("/resolutions/0/by").asString()).isEqualTo("asha");
        assertThat(rest.at("/resolutions/0/note").asString()).isEqualTo("by phone");
        assertThat(balanceOf(client)).isEqualTo(Money.ofPaise(250_000));
        assertThat(ledger(payout, Account.LOSS)).isEqualTo(Money.ofPaise(250_000));
        assertThat(ledger(payout, Account.BANK)).isEqualTo(AMOUNT.negated());
        assertThat(openRisk(bank)).isEqualTo(Money.ZERO);
    }

    @Test
    void repeatingAnActionChangesNothing() {
        long id = caseWithALoss();
        String body = "{'action': 'RECOVER', 'amountPaise': 100}";

        JsonNode first = json(resolve(id, "same", body));

        assertThat(json(resolve(id, "same", body))).isEqualTo(first);
        assertThat(balanceOf(client)).isEqualTo(AMOUNT.minus(Money.ofPaise(100)));
        assertProblem(resolve(id, "same", "{'action': 'RECOVER', 'amountPaise': 101}"), 422, "IDEMPOTENCY_KEY_REUSED");
    }

    /** Two people press the button together. The money is taken once. */
    @Test
    void twoPeopleCannotRecoverTheSameMoney() {
        long id = caseWithALoss();
        String body = "{'action': 'WRITE_OFF', 'amountPaise': 400000}";

        List<Integer> answers = IntStream.range(0, 8)
                .mapToObj(i -> CompletableFuture.supplyAsync(
                        () -> resolve(id, "k" + i, body).statusCode()))
                .toList()
                .stream()
                .map(CompletableFuture::join)
                .toList();

        assertThat(answers).containsOnlyOnce(200).containsOnly(200, 409);
        assertThat(openRisk(bank)).isEqualTo(Money.ZERO);
    }

    @Test
    void anActionMustFitTheCase() {
        long id = caseWithALoss();

        assertProblem(resolve(id, "a", "{'action': 'CONFIRM_NOT_PAID'}"), 409, "NOT_ALLOWED_NOW");
        assertProblem(resolve(id, "b", "{'action': 'EXPLAIN_ROW'}"), 409, "NOT_ALLOWED_NOW");
        assertProblem(resolve(id, "c", "{'action': 'PAY_CUSTOMER', 'amountPaise': 1}"), 409, "NOT_ALLOWED_NOW");
        assertProblem(resolve(id, "d", "{'action': 'RECOVER', 'amountPaise': 400001}"), 409, "NOT_ALLOWED_NOW");
        resolve(id, "e", "{'action': 'WRITE_OFF', 'amountPaise': 400000}");
        assertProblem(resolve(id, "f", "{'action': 'WRITE_OFF', 'amountPaise': 1}"), 409, "NOT_ALLOWED_NOW");
    }

    /** The customer has spent the money. Then only a write-off is possible, and nothing is half done. */
    @Test
    void moneyThatIsGoneCannotBeRecovered() {
        long id = caseWithALoss();
        owner.sql("UPDATE account SET available_paise = 99 WHERE id = ?")
                .param(client.account())
                .update();

        assertProblem(resolve(id, "a", "{'action': 'RECOVER', 'amountPaise': 100}"), 409, "INSUFFICIENT_BALANCE");

        JsonNode unchanged = json(get(operatorKey, "/v1/review-cases/" + id));
        assertThat(unchanged.get("openPaise").asLong()).isEqualTo(AMOUNT.paise());
        assertThat(unchanged.get("resolutions")).isEmpty();
    }

    /** The bank says yes, its files say no. A person asks the bank, and the money goes back to the customer. */
    @Test
    void theBankConfirmsToAPersonThatItDidNotPay() {
        UUID payout = requestPayout();
        learn(payout, FactKind.SUCCESS);
        learn(payout, FactKind.ABSENT);
        assertThat(statusOf(payout)).isEqualTo("IN_REVIEW");

        JsonNode resolved = json(resolve(openCaseOf(payout), "a", "{'action': 'CONFIRM_NOT_PAID'}"));

        assertThat(resolved.has("closedAt")).isTrue();
        assertThat(statusOf(payout)).isEqualTo("FAILED");
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
        assertThat(owner.sql("SELECT recorded_by FROM fact WHERE attempt_id = ? AND kind = 'CONFIRMED_NOT_PAID'")
                        .param(attempt(payout))
                        .query(String.class)
                        .single())
                .isEqualTo("asha");
    }

    /** We wrote a loss off, and then the bank returned the money after all. It belongs to nobody but the customer. */
    @Test
    void moneyThatIsNotOursGoesToTheCustomer() {
        UUID payout = requestPayout();
        letTheDeadlinePass(payout);
        facts.learn(row(payout, FactKind.SETTLED, AMOUNT, 1));
        resolve(openCaseOf(payout), "a", "{'action': 'RECOVER', 'amountPaise': 400000}");
        facts.learn(row(payout, FactKind.RETURNED, AMOUNT, 2));
        long id = openCaseOf(payout);
        assertThat(json(get(operatorKey, "/v1/review-cases/" + id))
                        .get("openPaise")
                        .asLong())
                .isEqualTo(-400_000);

        JsonNode resolved = json(resolve(id, "b", "{'action': 'PAY_CUSTOMER', 'amountPaise': 400000}"));

        assertThat(resolved.has("closedAt")).isTrue();
        assertThat(balanceOf(client)).isEqualTo(AMOUNT);
    }

    @Test
    void aRowOfNobodyBecomesACost() {
        long id = caseOfARow(1);
        JsonNode open = json(get(operatorKey, "/v1/review-cases/" + id));
        assertThat(open.at("/fileRow/reference").asString()).isEqualTo("FEE-1");
        assertThat(open.get("openPaise").asLong()).isEqualTo(1_500);

        JsonNode resolved = json(resolve(id, "a", "{'action': 'EXPLAIN_ROW', 'note': 'monthly fee'}"));

        assertThat(resolved.has("closedAt")).isTrue();
        assertThat(resolved.get("openPaise").asLong()).isZero();
        assertThat(owner.sql("SELECT sum(delta_paise) FROM ledger_entry WHERE bank_code = ? AND account = 'LOSS'")
                        .param(bank)
                        .query(Long.class)
                        .single())
                .isEqualTo(1_500);
        assertProblem(resolve(id, "b", "{'action': 'EXPLAIN_ROW'}"), 409, "NOT_ALLOWED_NOW");
    }

    @Test
    void listsCasesPageByPage() {
        List<Long> created = new ArrayList<>();
        for (int i = 1; i <= 51; i++) {
            created.add(caseOfARow(i));
        }
        resolve(created.getFirst(), "a", "{'action': 'EXPLAIN_ROW'}");

        assertThat(idsIn("open")).containsAll(created.subList(1, 51)).doesNotContain(created.getFirst());
        assertThat(idsIn("closed")).contains(created.getFirst()).doesNotContainAnyElementsOf(created.subList(1, 51));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{'action': 'BURN'}",
                "{'action': 'RECOVER'}",
                "{'action': 'RECOVER', 'amountPaise': 0}",
                "{'action': 'CONFIRM_NOT_PAID', 'amountPaise': 5}",
                "{'action': 'EXPLAIN_ROW', 'note': ' '}",
                "{'action': 'EXPLAIN_ROW', 'by': 'somebody else'}"
            })
    void refusesBadBodies(String body) {
        assertProblem(resolve(1, "a", body), 400, "INVALID_REQUEST");
    }

    @Test
    void refusesBadQuestions() {
        assertProblem(get(operatorKey, "/v1/review-cases?status=lost"), 400, "INVALID_REQUEST");
        assertProblem(get(operatorKey, "/v1/review-cases?cursor=x"), 400, "INVALID_REQUEST");
        assertProblem(get(operatorKey, "/v1/review-cases/999999999"), 404, "NOT_FOUND");
        assertProblem(resolve(999_999_999, "a", "{'action': 'EXPLAIN_ROW'}"), 404, "NOT_FOUND");
    }

    @Test
    void clientsSeeNoCases() {
        assertProblem(get(clientKey, "/v1/review-cases"), 403, "FORBIDDEN");
        assertProblem(get(clientKey, "/v1/review-cases/1"), 403, "FORBIDDEN");
        assertProblem(
                post(clientKey, "/v1/review-cases/1/resolutions", "a", "{\"action\": \"EXPLAIN_ROW\"}"),
                403,
                "FORBIDDEN");
    }

    private List<Long> idsIn(String status) {
        List<Long> ids = new ArrayList<>();
        String cursor = "0";
        while (cursor != null) {
            JsonNode page = json(get(operatorKey, "/v1/review-cases?status=" + status + "&cursor=" + cursor));
            assertThat(page.get("items").size()).isLessThanOrEqualTo(50);
            page.get("items").forEach(item -> ids.add(item.get("id").asLong()));
            cursor = page.has("nextCursor") ? page.get("nextCursor").asString() : null;
        }
        assertThat(ids).isSorted().doesNotHaveDuplicates();
        return ids;
    }

    private UUID requestPayout() {
        HttpResponse<String> created =
                post(clientKey, "/v1/payouts", "k1", """
                {"accountId": "%s", "amountPaise": %d, "bankCode": "%s", "beneficiaryToken": "ben_9f31c2"}
                """.formatted(client.account(), AMOUNT.paise(), bank));
        return UUID.fromString(json(created).get("id").asString());
    }

    private long caseWithALoss() {
        UUID payout = requestPayout();
        letTheDeadlinePass(payout);
        facts.learn(row(payout, FactKind.SETTLED, AMOUNT, 1));
        return openCaseOf(payout);
    }

    private long caseOfARow(int number) {
        owner.sql("""
                INSERT INTO bank_file VALUES (?, ?, '\\x00', 100, 0, 0, now(), now()) ON CONFLICT DO NOTHING
                """).params(bank, DAY).update();
        owner.sql("INSERT INTO bank_file_row VALUES (?, ?, ?, ?, 'DEBIT', 1500, now(), now())")
                .params(bank, DAY, number, "FEE-" + number)
                .update();
        transaction.executeWithoutResult(
                _ -> reviews.takeUnexplainedRow(bank, new RowId(DAY, number), Money.ofPaise(-1_500), Instant.now()));
        return owner.sql("SELECT id FROM review_case WHERE bank_code = ? AND row_number = ?")
                .params(bank, number)
                .query(Long.class)
                .single();
    }

    /** The timer of the running service does the rest. */
    private void letTheDeadlinePass(UUID payout) {
        owner.sql("UPDATE payout SET refund_deadline = now() WHERE id = ?")
                .param(payout)
                .update();
        owner.sql("UPDATE timer SET due_at = now() WHERE payout_id = ?")
                .param(payout)
                .update();
        Awaitility.await()
                .atMost(Duration.ofSeconds(20))
                .until(() -> statusOf(payout).equals("REFUNDED"));
    }

    private String statusOf(UUID payout) {
        return json(get(clientKey, "/v1/payouts/" + payout)).get("status").asString();
    }

    private long openCaseOf(UUID payout) {
        return json(get(operatorKey, "/v1/payouts/" + payout + "/explanation"))
                .at("/openCase/id")
                .asLong();
    }

    private void learn(UUID payout, FactKind kind) {
        facts.learn(StoredFact.message(attempt(payout), kind, StoredFact.Source.CALLBACK, kind.name(), Instant.now()));
    }

    private static StoredFact row(UUID payout, FactKind kind, Money amount, int number) {
        return StoredFact.fileRow(attempt(payout), kind, amount, new RowId(DAY, number), Instant.now());
    }

    private static UUID attempt(UUID payout) {
        return attemptsOf(payout).getFirst();
    }

    private HttpResponse<String> resolve(long id, String key, String body) {
        return post(operatorKey, "/v1/review-cases/" + id + "/resolutions", key, body.replace('\'', '"'));
    }
}
