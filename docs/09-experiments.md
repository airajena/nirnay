# 09 · Experiments

> Is Nirnay better than simpler designs, and how is that measured fairly? **No results yet.** Each experiment is described before it is run, so that the result cannot shape the question.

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

None yet.
