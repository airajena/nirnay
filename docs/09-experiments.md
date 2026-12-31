# 09 · Experiments

> Is Nirnay better than simpler designs, and how is that measured fairly? All five experiments are done. Each one was described before it was run, so that the result could not shape the question.

## 1. Rules for every experiment

1. Every design gets the same seeds, the same banks and the same faults.
2. Rival designs are built with care. Beating a foolish design proves nothing.
3. Rows in which Nirnay does not win are published too.
4. Every result has its command, seeds, settings, machine and commit.
5. Fault rates are invented. Results compare designs; they do not predict real banks.

## 2. The rivals

| Name | What it does on silence |
|---|---|
| **Retry** | Sends a new attempt after a timeout |
| **Refund on timeout** | Gives the money back at once |
| **Ask and resend** | Asks the bank, and resends the same reference if there is no record |
| **Hold and wait** | Holds the money, asks three times, never trusts "not found", never refunds in doubt. The file decides |
| **Nirnay** | [Design](03-design.md) |

Hold and wait is the one that matters. It is as safe as Nirnay and much simpler.

## 3. Bank types

| Bank | Repeated reference | Expired request |
|---|---|---|
| A | Ignored for ever | Accepted |
| B | Ignored for 5 minutes, then paid again | Accepted |
| C | Paid again | Rejected |
| D | Paid again | Accepted |

## 4. Experiments

### E1. Is it safe, and is it better? (M2)

25,000 payouts per design and bank type. Measured: double payments, losses that no book shows, payouts completed, time until certain (p50, p90, p99), customers still waiting after the deadline, refunds that were paid after all.

**Expectation:** no double payment for Nirnay and for hold and wait. On bank C, Nirnay completes more payouts and is certain much earlier. On A, B and D the only gain is that nobody waits past the deadline.

**Decision:** if the gain on bank C is not clear, stop the project after M2.

### E2. A lying bank (M2)

Two percent of answers are wrong in each direction, and two percent of payments have a wrong amount. Measured: difference between the books and the bank's record, payouts without an end, open risk.

**Expectation:** double payments happen, because the bank breaks its profile. The difference is still ₹0.

### E3. An outage (M2 in the simulation, M9 on the real stack)

A bank is down for two hours while 20,000 payouts wait for an answer. When it returns, it can handle 100 requests per second, and 50 of those are new payouts. Measured: checks per payout, new payouts that fail in the next 30 minutes, time until 95% are answered.

Rivals here: asking every 30 seconds, growing random delays, a circuit breaker without a shared limit, three checks at fixed times.

**Expectation:** growing random delays do no harm to new payouts, but need more checks and more time.

**Also vary** the bank's capacity, the shared limit and the length of the outage, to find where the shared limit stops helping.

### E4. Copies (M9)

1, 2, 4 and 8 gateways against one bank. Measured: checks above the limit, and how much of the limit stays unused.

### E5. Load (M12)

Payouts per second on one laptop until p99 passes 100 ms, and which part gives up first. Requests are sent on a fixed schedule and timed from the moment they should have been sent, so that a stall counts for everybody who had to wait.

## 5. Results

All results below come from one laptop with JDK 25. E1 to E3 count simulated events, not speed, so every machine gives the same numbers. Fault rates are the defaults of [10](10-bank-simulator.md).

### E1. Is it safe, and is it better?

`./gradlew :nirnay-sim:compare`, 25,000 payouts per line, seeds 0 to 24,999, no shared risk limit.

| Bank | Design | Paid twice | Books differ from bank | Completed | Certain p50 | p90 | p99 | Waiting after 30 h | Refunded, then paid |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| A | Retry | 10,049 | 9,385 | 86.4% | 8.3 s | 4.0 h | 26.4 h | 133 | 0 |
| A | Refund on timeout | 0 | 10,316 | 24.8% | 5.0 s | 5.0 s | 8.9 s | 0 | 10,316 |
| A | Ask and resend | 0 | 0 | 85.5% | 15.0 s | 1.8 min | 41.0 min | 0 | 0 |
| A | Hold and wait | 0 | 0 | 80.9% | 25.5 s | 16.6 h | 36.4 h | 697 | 0 |
| A | **Nirnay** | 0 | 0 | 80.8% | 25.5 s | 16.6 h | 36.4 h | 0 | 33 |
| B | Retry | 10,049 | 9,385 | 86.4% | 8.3 s | 4.0 h | 26.4 h | 133 | 0 |
| B | Refund on timeout | 0 | 10,316 | 24.8% | 5.0 s | 5.0 s | 8.9 s | 0 | 10,316 |
| B | Ask and resend | 3,071 | 3,233 | 84.8% | 15.0 s | 1.8 min | 36.4 min | 0 | 0 |
| B | Hold and wait | 0 | 0 | 80.9% | 25.5 s | 16.6 h | 36.4 h | 697 | 0 |
| B | **Nirnay** | 0 | 0 | 80.8% | 25.5 s | 16.6 h | 36.4 h | 0 | 33 |
| C | Retry | 7,117 | 6,596 | 82.4% | 8.3 s | 13.8 h | 31.9 h | 360 | 0 |
| C | Refund on timeout | 0 | 7,936 | 24.8% | 5.0 s | 5.0 s | 8.9 s | 0 | 7,936 |
| C | Ask and resend | 8 | 8 | 85.5% | 15.0 s | 1.8 min | 41.8 min | 0 | 0 |
| C | Hold and wait | 0 | 0 | 73.5% | 25.5 s | 26.9 h | 45.3 h | 2,082 | 0 |
| C | **Nirnay** | 0 | 0 | 80.4% | 25.5 s | 1.8 h | 24.8 h | 0 | 0 |
| D | Retry | 10,049 | 9,385 | 86.4% | 8.3 s | 4.0 h | 26.4 h | 133 | 0 |
| D | Refund on timeout | 0 | 10,316 | 24.8% | 5.0 s | 5.0 s | 8.9 s | 0 | 10,316 |
| D | Ask and resend | 3,120 | 3,284 | 84.8% | 15.0 s | 1.8 min | 36.4 min | 0 | 0 |
| D | Hold and wait | 0 | 0 | 80.9% | 25.5 s | 16.6 h | 36.4 h | 697 | 0 |
| D | **Nirnay** | 0 | 0 | 80.8% | 25.5 s | 16.6 h | 36.4 h | 0 | 33 |

How to read it:

- **Completed** means that the beneficiary has the money and the customer paid for it. Payments that came back do not count.
- **Certain** is the time from the request until the design believes that it knows the outcome. The first three rivals believe the first good answer and never look again. That is why they are fast, and why their books can be wrong.
- The first three rivals read the file only for payouts that are still open. A company that compares every row would find the lost money later, but it would still be gone.
- The faults are far worse than in reality, so the size of the numbers means little. Only the comparison counts.

**Where Nirnay wins.** On bank C, against hold and wait: 80.4% instead of 73.5% completed, nine in ten payouts certain after 1.8 hours instead of 26.9, and nobody waits past the deadline instead of 2,082 customers. Both never paid twice.

**Where it does not win:**

- **Bank A.** Ask and resend is as good or better in every column. If a bank really remembers references for good, resending is safe and fast. [ADR-004](adr/ADR-004-send-once.md) accepts this price, because we cannot see when a bank starts to forget.
- **Banks A, B and D.** Nirnay is no faster than hold and wait. It ends the wait of 697 customers, and pays for it with 33 refunds that were paid after all. Those are losses until somebody recovers them.
- **Bank C.** Ask and resend completes more payouts and is certain sooner. It also pays 8 of 25,000 twice.

### E2. A lying bank

`./gradlew :nirnay-sim:compare --args="--lying"`, same seeds. Two percent wrong answers in each direction and two percent wrong amounts.

| Bank | Design | Paid twice | Books differ from bank | Completed | Never certain | Waiting after 30 h |
|---|---|---:|---:|---:|---:|---:|
| A | Ask and resend | 400 | 991 | 85.5% | 0 | 0 |
| A | Hold and wait | 304 | 0 | 80.4% | 0 | 697 |
| A | **Nirnay** | 304 | 0 | 80.3% | 0 | 0 |
| C | Ask and resend | 408 | 999 | 85.5% | 0 | 0 |
| C | Hold and wait | 235 | 0 | 73.1% | 0 | 2,085 |
| C | **Nirnay** | 274 | 0 | 79.8% | 0 | 0 |

As expected, nobody can prevent double payments if the bank says "declined" and pays. The books of Nirnay still equal the bank's record in every case, every payout ends, and no risk is left open once people have closed their cases. Nirnay pays twice more often than hold and wait on bank C, because it makes more attempts.

### E3. An outage

**In the simulation.** `./gradlew :nirnay-sim:outage`, seed 1.

| Plan | Checks per payment | Most for one payment | Most in one second after the return | New payouts failed | Time until 95% are answered |
|---|---:|---:|---:|---:|---:|
| Every 30 seconds | 233.7 | 248 | 722 | 8.6% | 4 min |
| Growing random delays | 8.2 | 11 | 24 | 0.0% | 35 min |
| Circuit breaker, no shared limit | 2.4 | 9 | 384 | 7.1% | 9 min |
| Three checks at fixed times | 3.0 | 3 | 0 | 0.0% | waits for the file |
| Nirnay with a fixed limit | 1.0 | 2 | 40 | 0.0% | 8 min |
| **Nirnay** | 1.0 | 2 | 40 | 0.0% | 8 min |

Growing random delays are gentle and simple. They need eight times as many checks and four times as long. The length of the outage changes nothing for Nirnay.

**A fixed limit is only as good as its number.** The first version of Nirnay had one. If the bank came back weaker than expected, new payouts paid for it, more than with any rival. Now the limit is cut in half when more than one in ten checks fail:

| Bank handles per second | Growing random delays: failed, time | Circuit breaker: failed, time | Fixed limit of 40: failed, time | Nirnay, at most 40: failed, time |
|---:|---:|---:|---:|---:|
| 60 | 2.0%, 37 min | 6.2%, 47 min | **13.4%**, 12 min | 3.2%, 29 min |
| 80 | 0.0%, 35 min | 10.2%, 25 min | 3.5%, 9 min | 0.8%, 12 min |
| 100 | 0.0%, 35 min | 7.1%, 9 min | 0.0%, 8 min | 0.0%, 8 min |
| 200 | 0.0%, 35 min | 1.7%, 2 min | 0.0%, 8 min | 0.0%, 8 min |
| 400 | 0.0%, 35 min | 0.0%, 1 min | 0.0%, 8 min | 0.0%, 8 min |

A bank with very little room is still better off with growing random delays: 2.0% against 3.2%. A strong bank would be done sooner without any limit.

A highest value that was set too high does less harm as well:

| Highest value per second | Fixed limit: failed, time | Nirnay: failed, time |
|---:|---:|---:|
| 20 | 0.0%, 16 min | 0.0%, 16 min |
| 40 | 0.0%, 8 min | 0.0%, 8 min |
| 60 | 1.9%, 6 min | 0.4%, 7 min |
| 80 | 4.1%, 5 min | 0.5%, 7 min |

**With real copies.** `./gradlew :nirnay-gateway:experiment`: two copies of the gateway on a real PostgreSQL. The bank is down for 10 seconds, 1,500 payments wait for an answer, and 50 new payouts per second arrive for 90 seconds.

The first run failed, and that is the most useful result of this experiment. While the bank was down, new payouts had waited, and on its return they all went out at once. The bank refused many, counted as down again, and so on. The simulation had not shown this, because there new payouts never wait. Two changes followed: payments return slowly too, and a bank only counts as down after a second without any success.

| Bank handles per second | New payouts with unknown outcome, first run | After the changes | Waiting payments answered |
|---:|---:|---:|---:|
| 60 | 44.3% | 6.0% | not within 90 s |
| 80 | 26.9% | 1.0% | 95% after 84 s |
| 100 | 0.0% | 0.5% | 95% after 65 s |

In the first run, the first column also counts payouts that were not sent in time. After the changes there were none of those. These numbers come from real time on one laptop, so they change a little with every run.

### E4. Copies

`./gradlew :nirnay-gateway:experiment`, 20 seconds each, limit 40 per second.

| Copies | Checks above the limit | Limit left unused | Most within any second of real time |
|---:|---:|---:|---:|
| 1 | 0 | 0.0% | 80 |
| 2 | 0 | 0.0% | 80 |
| 4 | 0 | 0.0% | 80 |
| 8 | 0 | 0.0% | 80 |

The limit holds and is used up, whatever the number of copies. The last column shows the price of simple windows: permits are taken at the start of each second, and two full seconds can touch. So the bank can see twice the limit within one second of real time ([ADR-011](adr/ADR-011-shared-check-limit.md)).

### E5. Load

`./gradlew :nirnay-system:loadTest`: one copy of each service with the settings of production, PostgreSQL, Kafka, the simulated banks and the program that sends the requests, all on one laptop with 12 logical processors (i5-11400H) and 16 GB of memory. 15 seconds per step. Four banks take 0.55 seconds for an answer on average.

200 customers:

| Payouts per second | p50 | p99 | Slowest | 99% sent to the bank after | Processors in use, of 12 |
|---:|---:|---:|---:|---:|---:|
| **200** (NFR-5) | 6 ms | **11 ms** | 27 ms | 0.2 s | 4.8 |
| 400 | 6 ms | 19 ms | 44 ms | 0.2 s | 6.8 |
| 600 | 6 ms | 38 ms | 74 ms | 4.8 s | 8.3 |
| 800 | 7 ms | 50 ms | 151 ms | 11.2 s | 9.3 |
| 1,000 | 16 ms | 148 ms | 570 ms | 17.9 s | 10.9 |
| 1,300 | 223 ms | 788 ms | 1,868 ms | 28.2 s | 11.8 |

No request failed, and every payout was sent in time. **Requests stay below 100 ms up to 800 per second.**

One customer who pays everything from one account:

| Payouts per second | p50 | p99 | Slowest | 99% sent to the bank after |
|---:|---:|---:|---:|---:|
| 100 | 6 ms | 13 ms | 20 ms | 0.2 s |
| 200 | 5 ms | 12 ms | 22 ms | 0.2 s |
| 400 | 6 ms | 16 ms | 42 ms | 0.2 s |
| 600 | 6 ms | 24 ms | 73 ms | 4.7 s |

**What gives up first** is sending, somewhere between 400 and 600 per second, and on purpose. The gateway keeps at most 64 payments open per bank. With 0.55 seconds per answer that is 115 per second and bank, or 460 for four banks. Above that, payouts wait in the queue, and customers notice nothing. The limit protects the banks, so it stays.

To see what comes next, the same test ran with 256 open calls (`-Pcalls=256`). The queue is gone, and the processors of the laptop are the limit:

| Payouts per second | p99 | Failed | 99% sent to the bank after | Processors in use, of 12 |
|---:|---:|---:|---:|---:|
| 600 | 43 ms | 0 | 0.2 s | 9.1 |
| 800 | 180 ms | 0 | 0.6 s | 11.7 |
| 1,000 | 728 ms | 108 of 15,000 | 4.3 s | 11.8 |

**What the first measurements found.** All three were mistakes of ours. The first two need load to show. The third appeared after the first was corrected, and the random kills found it:

| Found | Before | After |
|---|---|---|
| Each copy read all six partitions with one thread | From 600 per second on, attempts expired unsent | One reader for each partition |
| Every new payout locked the row of its account at once, to check a foreign key. PostgreSQL had to write the list of all waiting requests into each new version of the row | One customer, 100 per second: p99 3.0 s | 13 ms. The key is checked at the commit, and the money is taken last |
| With several readers on virtual threads, a copy could go silent for ever after its start | 21 of 200 runs under random kills | Platform threads ([ADR-015](adr/ADR-015-platform-threads.md)) |

**Limits of this measurement.** Everything shares one laptop, so a real installation has other numbers. This disk confirms a write after 27 microseconds. A server that waits for a safe write needs more time for every commit.

### Decision after M2

**Go on.** S1, S2 and S4 hold in 800,000 runs from 100,000 seeds, and the gain on banks that honour expiry is clear. S3 also asked for "never worse for others". That is missed by a little: on banks A, B and D, 33 of 25,000 payouts were refunded and then paid. This is the price of the deadline. A risk limit of zero switches it off, and on these banks Nirnay then does the same as hold and wait.
