# 07 · Failure modes

> What can break, what Nirnay does, and which test proves it. "Test" names the milestone in which the test is built.

## 1. The bank

| # | Failure | What happens | Proof |
|---|---|---|---|
| B1 | No answer | No fact. `UNKNOWN`, money held, status checks start | M2, M6 |
| B2 | Success arrives after hours | Becomes a fact, the books follow | M1, M2 |
| B3 | Same message many times | Unique source key, nothing is posted twice | M3 |
| B4 | "Not found", but the request is still on its way | Proves nothing unless the bank honours expiry and the time has passed | M2 |
| B5 | "Declined", then paid | The file wins. The loss is risk, a case opens | M1, M2 |
| B6 | "Paid", then in no file | Case `NO_FILE_WILL_SETTLE_IT` | M1, M2 |
| B7 | Wrong amount | The books take the bank's amount. The difference is risk | M1, M2 |
| B8 | Debit without a known reference | `UNEXPLAINED`, a case opens | M7, M8 |
| B9 | Money returned after days | `RETURNED`, money given back | M1, M2 |
| B10 | Forgets references, so a repeat would pay twice | We never repeat a reference | M2, M6 |
| B11 | Very slow | Own worker pool per bank, call timeout | M6 |
| B12 | Down for hours | Sending and checking stop, one probe, slow return of both | M9 |
| B13 | Broken or half answer | Treated as no answer | M6 |
| B14 | Forged callback | Signature check, `401`, counter | M6 |
| B15 | Breaks the connection instead of answering | Treated as no answer. The HTTP client must not repeat the call on its own | M10 |

## 2. The bank's file

| # | Failure | What happens | Proof |
|---|---|---|---|
| F1 | Late | Attempts wait. Nothing is concluded. Alert after the expected time | M7 |
| F2 | Cut off | Trailer missing or wrong, whole file rejected, alert | M7 |
| F3 | Sent twice | Same hash, ignored | M7 |
| F4 | Different file for the same day | Not loaded, alert. A person decides | M7 |
| F5 | We crash while loading | The transaction is gone, the file is loaded again | M7 |
| F6 | We crash while applying rows | `applied_at` is set in the same transaction as the fact, so the rest continues | M7 |
| F7 | A bank hangs while we ask for its file | Each bank has its own round, so the files of others are not late | M11 |

## 3. Our services

| # | Failure | What happens | Proof |
|---|---|---|---|
| S1 | Gateway dies after the claim, before the call | `SENDING` stays, no fact, checks and file decide | M6 |
| S2 | Gateway dies after the call, before storing the reply | Same as S1 | M6 |
| S3 | Gateway freezes, then sends late | Closed by the bank's expiry check, or by the wander time in the profile | M2 |
| S4 | Two gateways take the same command | One `UPDATE` wins | M6 |
| S5 | Payouts dies in the middle of a transaction | PostgreSQL rolls it back, Kafka delivers again | M4 |
| S6 | Two messages for one payout at once | The payout row lock puts them in a row | M3 |
| S7 | Two timers fire for one payout | Same lock, and `SKIP LOCKED` on timers | M4 |
| S8 | A hundred refunds at once | The row of the limit is locked from the check until the refund is booked | M8 |
| S9 | A copy runs an old version during an update | Messages ignore unknown fields. Tables change in steps that both versions understand | M4 for messages. Tables: a rule for every change, not a test |

## 4. Infrastructure

| # | Failure | What happens | Proof |
|---|---|---|---|
| I1 | Kafka down | Requests are still accepted. Messages wait in the outbox | M4 |
| I2 | PostgreSQL down | `503`. Nothing is accepted that could be lost | M3 |
| I3 | Kafka delivers twice | Unique keys | M4 |
| I4 | A message cannot be read | Goes to the dead topic, alert, the rest continues | M4 |
| I5 | Our clock is wrong by a few seconds | The "not found" margin covers it. Expiry is checked by the bank | M2 |
| I6 | Copies die at any moment, connections break or stall | Every step can be repeated or is counted before it is taken | M10 |
| I7 | PostgreSQL cannot be reached while a service starts | The service ends itself, and Docker starts it again | M10 |

## 5. What is not covered

- **A clock that is wrong by minutes.** Status checks and expiry would be misjudged. Servers must use time synchronisation, and an alert watches the difference to PostgreSQL's clock.
- **A bank that lies in its file.** The file is our truth. If it is wrong, we are wrong in the same way.
- **A lost database without a backup.** Backups are an operations task outside this project.
