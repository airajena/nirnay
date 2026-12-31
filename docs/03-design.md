# 03 · Design

> How Nirnay works, and why. Requirement IDs (FR, NFR, G) are defined in [02](02-requirements.md). Decisions with a real alternative have a [decision record](adr/README.md).

## 1. Overview

```mermaid
flowchart LR
    C[Client] -->|REST| P
    subgraph P [nirnay-payouts]
        D[nirnay-core<br/>plain Java rules] --- DB1[(PostgreSQL<br/>facts, books,<br/>files, timers)]
    end
    P -->|bank-commands| K[(Kafka)]
    K --> G
    subgraph G [nirnay-gateway]
        W[Senders and checkers<br/>one pool per bank] --- DB2[(PostgreSQL<br/>send tasks,<br/>check limits)]
    end
    G -->|bank-facts| K
    K --> P
    G <-->|pay, status, callback| B[nirnay-bank<br/>simulator]
    B -->|daily file| P
```

| Module | Job | Why it is separate |
|---|---|---|
| `nirnay-core` | Verdict, books, next action | Pure rules without a framework, so they can be tested completely |
| `nirnay-payouts` | API, facts, books, files, timers, review cases | Verdict and books must change in one transaction, so they live together |
| `nirnay-gateway` | Sends, checks, receives callbacks, protects the bank | Slow or broken banks fail here. Only this service can move money at a bank |
| `nirnay-messaging` | Outbox, message formats, dead messages | Both services need exactly the same. It holds no payment rules |
| `nirnay-bank` | Plays several banks, badly | Stands for an outside company and keeps the answer key |
| `nirnay-sim` | Runs the rules against simulated banks in one thread | Finds rare histories quickly and repeats them exactly |

One service would work at this size. The gateway is split off because a hanging bank must not take the API down, and because bank keys should live in one small place ([ADR-007](adr/ADR-007-two-services.md)).

## 2. The core idea

Most payment systems move a payment from state to state as messages arrive. Every unexpected order then needs its own special case.

Nirnay stores each message as a **fact** that never changes. After every new fact, it computes the verdict from the whole set. A function over a set has no order, so there are no special cases for order ([ADR-002](adr/ADR-002-facts-in-verdict-out.md)).

```
facts + decisions  ──►  rulings  ──►  target books  ──►  post the difference
                                 └──►  next action, review reasons, status
```

## 3. Facts

A **payout** is what the client asked for. An **attempt** is one instruction to one bank, with its own unique reference. A payout has up to three attempts.

| Fact | Meaning | Source |
|---|---|---|
| `NOT_SENT` | We can prove the request never left us | Gateway |
| `SUCCESS` | Bank says paid | Reply, callback, status check |
| `DECLINED` | Bank says not paid; another attempt may work | Reply, callback, status check |
| `REFUSED` | Bank says not paid; another attempt cannot work, for example a closed account | Reply, callback, status check |
| `NOT_FOUND_FINAL` | Bank has no record, and none can appear any more | Status check |
| `SETTLED(row, amount)` | The file lists the payment | File |
| `RETURNED(row, amount)` | The file lists money coming back | File |
| `ABSENT` | No file that could list it does | Worked out from loaded files |
| `CONFIRMED_NOT_PAID` | The bank confirmed this to a person. Allowed only after `ABSENT` | Review case |

A timeout, a "still pending" and an early "not found" are stored for the history, but they prove nothing and never reach the rules.

Whether a "not found" is final is decided once, when it is stored, with the profile version of that attempt. Otherwise, editing a profile next month would change old verdicts ([ADR-005](adr/ADR-005-bank-profiles.md)).

## 4. The verdict

**Net** is the sum of all `SETTLED` amounts minus all `RETURNED` amounts. It can be below zero while a file lists a return but not yet its payment. The first matching line wins:

| # | Condition | Ruling | Verdict |
|---|---|---|---|
| 1 | A file row exists, net is zero or less | `FILE_SHOWS_RETURN` | `RETURNED` |
| 2 | A file row exists, net is above zero | `FILE_SHOWS_PAYMENT` | `PAID` |
| 3 | `CONFIRMED_NOT_PAID` | `BANK_CONFIRMED_NOT_PAID` | `NOT_PAID` |
| 4 | `SUCCESS` and any proof of not paid | `EVIDENCE_CONFLICTS` | `CONFLICT` |
| 5 | `SUCCESS` | `BANK_REPORTED_SUCCESS` | `PAID`, provisional |
| 6 | `NOT_SENT`, `DECLINED`, `REFUSED`, `NOT_FOUND_FINAL` or `ABSENT` | `PROVEN_NOT_PAID` | `NOT_PAID` |
| 7 | Nothing | `NO_PROOF` | `UNKNOWN` |

`UNKNOWN` and `CONFLICT` are called **in doubt**. The file is the bank's own record of what it did, so it beats every message.

**Two kinds of conflict.** While a file can still settle it, the money stays held and we wait. If `ABSENT` is one of the facts, no such file is expected any more. Then a person has to ask the bank, and a case opens at once.

## 5. The books

### 5.1 One formula

There is no posting per situation. We compute what the books **should** say, subtract what they say now, and post the difference ([ADR-003](adr/ADR-003-books-follow-the-verdict.md)).

For a payout of amount `A`:

- `moved` is the money that left the bank, over all attempts. For one attempt it is the net if a file mentions it, else `A` if the verdict is `PAID`, else zero.
- `givenBack` is true once we returned the customer's money.
- `recovered` and `writtenOff` are amounts decided in a review case.

Positive is a debit, negative a credit.

| Account | Should be |
|---|---|
| Customer | `A` unless `givenBack`; plus `recovered` |
| Hold | `-A` if no attempt is `PAID` and (not `givenBack` or an attempt is in doubt), else `0` |
| Bank | `-moved` |
| Loss | `writtenOff` |
| Risk | what makes the sum zero |

### 5.2 Every case for ₹4,000

| Situation | Customer | Hold | Bank | Loss | Risk |
|---|---|---|---|---|---|
| Waiting for an answer | +4,000 | -4,000 | 0 | 0 | 0 |
| Paid | +4,000 | 0 | -4,000 | 0 | 0 |
| Failed, money given back | 0 | 0 | 0 | 0 | 0 |
| Refunded while in doubt | 0 | -4,000 | 0 | 0 | **+4,000** |
| Refunded, then paid after all | 0 | 0 | -4,000 | 0 | **+4,000** |
| Then recovered from the customer | +4,000 | 0 | -4,000 | 0 | 0 |
| Or written off | 0 | 0 | -4,000 | +4,000 | 0 |
| Recovered, then returned by the bank | +4,000 | 0 | 0 | 0 | **-4,000** |
| Bank paid ₹4,001 | +4,000 | 0 | -4,001 | 0 | **+1** |
| Return listed, its payment not yet, money given back | 0 | 0 | +4,000 | 0 | **-4,000** |
| Paid twice by a bank that broke its profile | +4,000 | 0 | -8,000 | 0 | **+4,000** |

This table is a test in `nirnay-core`.

**Risk above zero is our money at stake. Risk below zero is somebody else's money in our hands.** If nothing is in doubt and risk is not zero, a person is needed. So wrong amounts and losses need no detection of their own.

**What this does not prove.** The sum is zero by construction, so "the ledger balances" says nothing. The real check compares the books with the simulated bank's own record (G2).

### 5.3 Order, and what it cannot promise

The same facts and decisions always give the same verdict and balances. But our decisions depend on timing: a success before the deadline prevents a refund, and one after it does not. Both histories end with correct books. They are still different histories.

That is why decisions are stored like facts and are inputs of the formula. If a recovery were posted by hand instead, the next bank message would recompute the books and silently undo it.

## 6. What happens next

The same evaluation returns the next action. The clock stays outside: the caller says whether the retry window is open and whether the deadline has passed.

| # | Situation | Action |
|---|---|---|
| 1 | Already given back, or an attempt is `PAID` | Wait |
| 2 | Something in doubt, deadline passed | Refund in doubt |
| 3 | Something in doubt | Wait |
| 4 | An attempt was returned, refused, or confirmed as not paid | Give back |
| 5 | No attempts left, or the retry window is closed | Give back |
| 6 | Otherwise | New attempt |

A payout without attempts reaches line 6, so the first attempt needs no special path. After `CONFIRMED_NOT_PAID` nothing is sent again: this bank has already contradicted itself on this payout.

**Reasons for a review case:**

| Reason | When |
|---|---|
| `NO_FILE_WILL_SETTLE_IT` | A conflict that includes `ABSENT` |
| `MONEY_AT_RISK` | Nothing in doubt, risk above zero |
| `MONEY_OWED` | Nothing in doubt, risk below zero |
| `DEADLINE_MISSED` | The deadline passed in doubt, and the limit had no room for a refund |

Reasons are computed, not remembered. When a late file removes the reason, the case closes itself.

## 7. When is "no" really "no"?

A new attempt is allowed only when every earlier one is proven not paid ([ADR-004](adr/ADR-004-send-once.md)). Three proofs are safe even if the bank does not recognise repeated references:

1. **It never left.** The gateway refused to send it, or could not even open a connection.
2. **It can no longer arrive.** The bank rejects expired requests, the time has passed, and the bank has no record.
3. **It is absent** from every file that could list it.

`DECLINED` also counts. It is the bank's word, so it is as good as the bank.

The price is time. If a bank neither removes duplicates nor rejects expired requests, an unanswered attempt waits for the file, often until the next day.

Banks differ, so these rules are data. A [bank profile](06-data-model.md#bank-profiles) says whether the bank honours expiry, how long after it "not found" can be trusted, and how long a request can wander. Profiles have versions, and an attempt keeps the version it was sent with.

## 8. The one transaction

Every new fact and decision in `nirnay-payouts` takes the same path:

1. Lock the payout row with `SELECT … FOR UPDATE`. This comes first, so step 3 sees everything committed before ([ADR-009](adr/ADR-009-lock-the-payout.md)).
2. Insert the fact or decision. If it already exists, stop.
3. Read all facts and decisions, and evaluate them in `nirnay-core`.
4. Carry out the next action: insert a decision, or an attempt with its outgoing message, or a timer. Then repeat from step 3 until the action is to wait.
5. Open, change or close the review case. Update the status.
6. Post the difference, once. Update the customer balance and the bank's used risk. Commit. This comes last, because all payouts of a customer change the same account row, and it stays locked until the commit ([E5](09-experiments.md#e5-load)).

Locks are always taken in the order payout, account, bank risk, so two transactions cannot wait for each other. No call to a bank or to Kafka happens while a payout is locked.

Timers follow the same path. A worker takes the next due timer together with the lock on its payout, and skips payouts that are busy at the moment.

Outgoing messages are rows in an **outbox**, written in the same transaction and published to Kafka afterwards. A message can therefore arrive twice, and unique keys make the second one harmless ([ADR-010](adr/ADR-010-outbox-and-kafka.md)).

## 9. Sending exactly one request per attempt

1. The gateway stores the command as a `send_task` in state `READY`. The attempt ID is the primary key, so a repeated command changes nothing.
2. A worker claims it. One `UPDATE` changes `READY` to `SENDING`, only if the expiry time has not passed. The same transaction creates the status check task. Commit.
3. If no row changed, stop. Someone else has it, or it expired.
4. Only now call the bank, outside any transaction.

A `READY` task past its expiry becomes `EXPIRED` and yields `NOT_SENT`. So does a claimed task whose worker notices, just before the call, that the time is over. A crash after step 2 leaves `SENDING` without a result. We cannot know whether the call was made, so there is no fact and the attempt stays `UNKNOWN`.

**Status checks** follow the same pattern: the check is counted first, then the question is asked. The time of the question is noted before the call, because it decides what "not found" proves. The next check is planned from the last one, so a gateway that was away for hours does not ask three times in a row.

**A pool per bank.** Every bank has one lane for sending and one for asking, each with a fixed number of open calls. A worker needs a free place before it claims a task, because the time of a claimed task is running. A hanging bank fills only its own lanes.

**The gap that remains.** A process can freeze between the last look at the clock and the call and send much later. No lock in our database can stop that, because the bank never sees our lock. Only the bank's own expiry check closes the gap. For other banks, the longest wander time in the profile must include the longest freeze we accept.

## 10. Refunds in doubt

At the deadline, a refund is a bet that the payment did not happen. Each bank has a limit for such bets ([ADR-006](adr/ADR-006-refund-in-doubt.md)):

```sql
SELECT bank_code FROM bank_risk
 WHERE bank_code = :bank AND used_paise + :amount <= limit_paise
   FOR NO KEY UPDATE;
```

No row means no room, and a case opens instead. The row stays locked until the refund is booked, so a hundred refunds at the same moment cannot pass the limit together. The customer's account is locked just before, to keep the order of locks from §8.

A payout that found no room is not forgotten. Everything new we learn about it evaluates it again, and then the refund can still happen.

`used_paise` is always the sum of all positive risk balances of the bank. Whenever a posting changes a payout's risk, the same transaction moves `used_paise` by the same difference:

| Event | Risk of the payout | Limit |
|---|---|---|
| Refund in doubt | 0 → 4,000 | 4,000 taken |
| Later proven not paid | 4,000 → 0 | 4,000 freed |
| Later proven paid | stays 4,000 | still taken, now a real loss |
| Recovered or written off | 4,000 → 0 | 4,000 freed |

Only the refund decision respects the limit. A bank that breaks its profile can push the used amount above it, because that is a fact and not a choice. Automatic refunds for that bank then stop until people have dealt with the losses.

## 11. Bank files

A wrong "absent" leads straight to a double payment. Three rules protect it ([ADR-008](adr/ADR-008-files-all-or-nothing.md)):

1. **All or nothing.** The rows are loaded in one transaction. The last line states the number of rows and the totals. If they differ, the file is rejected.
2. **An empty file is not a missing file.** Empty means nothing happened that day. Missing means we do not know.
3. **Every possible day must be loaded**, from the day the attempt was created to the day its longest wander time ends.

A timer looks for absent attempts with one query over the raw rows. It does not depend on who applied the last row, so no race can lose it, and a row that is loaded but not yet applied still counts as present.

Each row is applied in its own transaction. If one fails, the rows behind it still go through, and the failed one is tried again.

| The file says | Nirnay does |
|---|---|
| Our reference, another amount | Books the amount in the file. The difference is risk |
| Our reference twice | Books both. The second is risk |
| A reference we do not know, such as a fee | Posts it to `UNEXPLAINED`, so our bank balance still equals the bank's. Opens a case |
| A smaller return | Books it. The rest is risk |

## 12. When a bank goes down

1. **Notice.** Five failed calls in a row, and no success for a second, mark the bank as down, in the database, for all copies. The second matters: a bank with too many calls refuses some in a row and works again a moment later. Until the second is over, payments need a permit (4).
2. **Stop asking.** One probe goes out every 30 seconds. It uses the attempt with the most checks left, and never a last check. If no check fits, a waiting payment is the probe.
3. **Stop sending.** Commands wait as `READY` and expire, which is proof that nothing was sent. Without this, an outage would create thousands of new unknown payments.
4. **Return slowly.** Checks share one limit per bank and second: most checks left first, then the closest deadline. For ten minutes after an outage, payments need a permit too. Otherwise all that waited would go out at once and knock the bank over again.
5. **Follow the bank.** The limits start low and grow after every second that used them up. When more than one in ten calls failed in a second, the limit is cut in half. A failed payment also cuts the limit of checks, because checks can wait and new payments cannot.

The shared limit is one row per bank and second. A worker takes permission before it asks, so a crash can waste a permit but never exceed the limit ([ADR-011](adr/ADR-011-shared-check-limit.md)). Two full seconds can touch, so a burst at the border can reach twice the limit within one second of real time.

**"Still pending" and "could not ask" differ.** The first is an answer and uses up a check. The second returns the check only if no connection was opened. A payment without a connection is even proven not sent. After a timeout it stays counted, because the bank may have done the work.

## 13. Known limits

- A bank that breaks its profile can cause a double payment. We make it visible; we cannot prevent it.
- The freeze between claim and call (§9) is closed only by the bank.
- One PostgreSQL per service. If it is down, the service is down. Nothing is lost, and nothing is accepted.
- Bank behaviour, fault rates and traffic are simulated.
