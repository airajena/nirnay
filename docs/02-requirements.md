# 02 · Requirements

> Exactly what the system must do (FR) and how well (NFR). Each line has an ID, a milestone and a way to prove it. Code comments and tests refer to these IDs.

**Must** = version 1 is not finished without it. **Should** = planned for version 1, may be cut.

## 1. Guarantees

The tests attack these seven claims.

| ID | Guarantee |
|---|---|
| **G1** | A payout is never paid twice, as long as the bank behaves as its profile says. |
| **G2** | Once a bank file is loaded and applied, our bank account in the books equals that file, row by row. |
| **G3** | If a bank breaks its profile, the loss is visible in the books. It is never hidden. |
| **G4** | Verdict and balances depend on which facts and decisions we have, never on their order or how often they came. |
| **G5** | At most three status checks per attempt, the first after 90 seconds, and never more than the bank's shared limit across all copies. |
| **G6** | A refund decision never pushes a bank's money at risk above its limit. |
| **G7** | Every payout reaches a final state or has an open review case. |

G1 has a condition on purpose. No system can prevent a double payment if the bank says "declined" and pays anyway.

## 2. Functional requirements

### Payouts

| ID | Requirement | Priority | Milestone |
|---|---|---|---|
| FR-1 | A client can request a payout with an account, an amount in paise, a bank and a beneficiary token. The money is held in the same transaction. | Must | M3 |
| FR-2 | Repeating a request with the same idempotency key and body returns the first answer. A different body is refused. | Must | M3 |
| FR-3 | A payout above the available balance is refused and changes nothing. | Must | M3 |
| FR-4 | A client can read the status of a payout and whether it is still provisional. | Must | M3 |
| FR-5 | Anyone allowed to read a payout can ask why it has its status: every fact, the rule that decided, every decision and every posting. | Must | M3 |

### Verdict and books

| ID | Requirement | Priority | Milestone |
|---|---|---|---|
| FR-10 | Evidence is stored as facts that never change. The verdict is computed from all facts of an attempt ([design §4](03-design.md#4-the-verdict)). | Must | M1 |
| FR-11 | The books are computed from the verdicts and decisions, and only the difference is posted ([design §5](03-design.md#5-the-books)). | Must | M1 |
| FR-12 | The amount in the bank's file wins over the amount we asked for. | Must | M1 |
| FR-13 | The next action is computed by the same rules: wait, new attempt, give back, refund in doubt, or review ([design §6](03-design.md#6-what-happens-next)). | Must | M1 |
| FR-14 | A new attempt is created only when every earlier attempt is proven not paid. | Must | M1 |

### Talking to banks

| ID | Requirement | Priority | Milestone |
|---|---|---|---|
| FR-20 | One attempt is sent at most once, also after a crash, a repeated message, or with several copies running. | Must | M6 |
| FR-21 | An attempt that is not sent before its expiry time is never sent, and this counts as proof. | Must | M6 |
| FR-22 | Replies, callbacks and status checks become facts. Callbacks need a valid signature and a recent timestamp. | Must | M6 |
| FR-23 | "Not found" counts as proof only if the bank honours expiry and was asked after the expiry time plus a margin. | Must | M1, M6 |
| FR-24 | A message is matched only by its reference, never by amount or time. Without a known reference it is kept as unmatched. | Must | M6 |
| FR-25 | A status check is counted before it is made. | Must | M6 |
| FR-26 | After five failed calls in a row, and no success for a second, the bank counts as down. Sending and checking stop, except one probe every 30 seconds. Afterwards both return slowly. | Must | M9 |
| FR-27 | All copies share one limit on status checks per bank and second. It shrinks when calls fail. | Must | M9 |

### Bank files

| ID | Requirement | Priority | Milestone |
|---|---|---|---|
| FR-30 | A file is loaded completely or not at all. A wrong row count or total rejects it. | Must | M7 |
| FR-31 | An attempt counts as absent only when every file that could list it is loaded and none does. | Must | M7 |
| FR-32 | A row without a known reference is posted as unexplained and opens a case. | Must | M7, M8 |
| FR-33 | The same file twice changes nothing. Another file for the same day is not loaded and raises an alert. | Must | M7 |

### Refunds and review

| ID | Requirement | Priority | Milestone |
|---|---|---|---|
| FR-40 | At the refund deadline, a payout still in doubt is refunded if the bank's risk limit has room. A limit of zero switches this off. | Must | M8 |
| FR-41 | The used part of the risk limit always equals the open risk of that bank, so proof, recovery and write-off free it. | Must | M8 |
| FR-42 | A case opens by itself when a person is needed, and closes by itself when the reason disappears. | Must | M8 |
| FR-43 | A person can confirm "not paid", recover, write off, pay the customer what is owed, or explain a file row. Each records who did it. | Must | M8 |

## 3. Quality requirements

Numbers here are **targets**, chosen before measuring. Results are published in [09](09-experiments.md).

| ID | Requirement | Proof | Milestone |
|---|---|---|---|
| NFR-1 | The rules hold for every order of up to five facts and decisions. | Exhaustive test | M1 |
| NFR-2 | G1 to G7 hold in 100,000 seeded simulations with random crashes and faults. | Simulation | M2, extended later |
| NFR-3 | G1 to G7 hold on the real stack while services are killed at random, in 200 runs. | Chaos test | M10 |
| NFR-4 | Two copies of each service can run side by side at any time. | Race and chaos tests | M10 |
| NFR-5 | 200 new payouts per second on one laptop, with p99 of the request below 100 ms. | Load test | M12 |
| NFR-6 | A bank that hangs does not slow requests or other banks. | Fault test | M6 |
| NFR-7 | The core has no framework, clock, random number, floating point or unordered collection in its results. | Build check | M1 |
| NFR-8 | The core has at least 95% line coverage, and at least 90% of planted code changes are caught by its tests. | Coverage and mutation test | M1 |
| NFR-9 | Compiler warnings, formatting errors and possible null errors fail the build. | Build | M0 |
| NFR-10 | No secret is in the repository. No account number, key or token is in a log. | Secret scan, log test | M0, M11 |
| NFR-11 | One command starts the system, and one command runs all tests. | CI on Linux. The parts without containers also on macOS and Windows | M10 |
| NFR-12 | Every alert has been fired by breaking the system on purpose. | Game day | M11 |

## 4. Limits and timings

All are settings. The defaults are modelled on public reports about bank transfers in India, not on a contract with a bank.

| Setting | Default | Belongs to |
|---|---|---|
| Attempts per payout | 3 | Service |
| Wait before attempt 2 and 3 when nothing was sent | 1 min, 5 min | Service |
| Refund deadline | 30 hours after the request | Service |
| No new attempt later than | 6 hours before the deadline | Service |
| Request valid for | 60 s | Bank profile |
| "Not found" trusted after | expiry + 60 s | Bank profile |
| Longest time a request can wander | 6 hours | Bank profile |
| Status checks | after 90 s, 10 min, 110 min; at most 3 | Gateway |
| Shared status check limit | at most 40 per second, starting at 10 | Gateway |
| Risk limit | set per bank; 0 = off | Bank |
| Bank call timeout | 5 s | Gateway |
