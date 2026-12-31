# 09 · Experiments

> Is Nirnay better than simpler designs, and how is that measured fairly? E1 to E3 are done, E4 and E5 follow. Each experiment is described before it is run, so that the result cannot shape the question.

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

All results below come from one laptop with JDK 25. They count simulated events, not speed, so every machine gives the same numbers. Fault rates are the defaults of [10](10-bank-simulator.md).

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

`./gradlew :nirnay-sim:outage`, seed 1.

| Plan | Checks per payment | Most for one payment | Most in one second after the return | New payouts failed | Time until 95% are answered |
|---|---:|---:|---:|---:|---:|
| Every 30 seconds | 233.7 | 248 | 722 | 8.6% | 4 min |
| Growing random delays | 8.2 | 11 | 24 | 0.0% | 35 min |
| Circuit breaker, no shared limit | 2.4 | 9 | 384 | 7.1% | 9 min |
| Three checks at fixed times | 3.0 | 3 | 0 | 0.0% | waits for the file |
| **Nirnay** | 1.0 | 2 | 40 | 0.0% | 8 min |

Growing random delays are gentle and simple. They need eight times as many checks and four times as long. The length of the outage changes nothing for Nirnay.

**Where the shared limit stops helping.** It is only as good as its number:

| Shared limit per second | New payouts failed | Time until 95% are answered |
|---:|---:|---:|
| 10 | 0.0% | 32 min |
| 20 | 0.0% | 16 min |
| 40 | 0.0% | 8 min |
| 50 | 0.0% | 6 min |
| 60 | 1.9% | 6 min |
| 80 | 4.1% | 5 min |

| Bank handles per second | Growing random delays: failed, time | Circuit breaker: failed, time | Nirnay with a limit of 40: failed, time |
|---:|---:|---:|---:|
| 60 | 2.0%, 37 min | 6.2%, 47 min | **13.4%**, 12 min |
| 80 | 0.0%, 35 min | 10.2%, 25 min | 3.5%, 9 min |
| 100 | 0.0%, 35 min | 7.1%, 9 min | 0.0%, 8 min |
| 200 | 0.0%, 35 min | 1.7%, 2 min | 0.0%, 8 min |
| 400 | 0.0%, 35 min | 0.0%, 1 min | 0.0%, 8 min |

If the bank comes back weaker than expected, a fixed limit hurts new payouts more than any rival does. If the bank comes back strong, the limit only costs time. So the limit has to be set carefully low, and M9 has to look at whether it should follow the failures it sees.

### Decision after M2

**Go on.** S1, S2 and S4 hold in 800,000 runs from 100,000 seeds, and the gain on banks that honour expiry is clear. S3 also asked for "never worse for others". That is missed by a little: on banks A, B and D, 33 of 25,000 payouts were refunded and then paid. This is the price of the deadline. A risk limit of zero switches it off, and on these banks Nirnay then does the same as hold and wait.
