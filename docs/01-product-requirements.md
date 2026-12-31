# 01 · Product requirements

> Why Nirnay exists, for whom, and how we know it worked. No technical design here.

**Status:** accepted for version 1 · **Owner:** Aira Jena · **Updated:** 2026-12-31

## 1. The problem

A company sends ₹4,000 to a bank, and the bank does not answer. The money may have moved or it may not have. Every simple reaction is wrong:

| Reaction | What goes wrong |
|---|---|
| Send it again | The person may be paid twice |
| Give the money back | The first payment may still go through, and the money is lost |
| Wait forever | The customer's money is stuck |
| Keep asking the bank | Thousands of payments do the same, and the questions can keep a weak bank down |

Over the next days the bank may send a late success, the same message twice, a "not found" that is only true for now, or an end-of-day file that disagrees with all of these.

This is not rare. Banks and payment networks have outages, and regulators set deadlines for failed transfers. In India, the central bank's rules ask for a failed instant transfer to be reversed within a day, and set a daily compensation after that ([RBI](https://www.rbi.org.in/Scripts/NotificationUser.aspx?Id=13807)). So two pressures pull in opposite directions: **you may not keep asking, and you may not keep waiting.**

## 2. What Nirnay does

> Nirnay decides what really happened to an unanswered bank payment, repairs the books when the evidence changes, and does not flood a bank that is already down.

It accepts a payout, sends it to a bank at most once per attempt, and collects every piece of evidence about it. From all the evidence together it works out a verdict. The books follow the verdict, also when it changes days later.

## 3. Who uses it

| User | Needs |
|---|---|
| **Client application** | One call to request a payout. A status it can trust, including whether the status can still change. |
| **Operations person** | A short list of the cases that need a human, each with its full history. A safe way to close them. |
| **On-call engineer** | To see at once which bank is in trouble and how much money is in doubt. |
| **The bank** | Not to be flooded with questions while it is recovering. |

In this project the bank is a simulator, and it keeps the answer key.

## 4. Goals

1. **Never pay twice**, as long as the bank behaves as described in its profile.
2. **Books that equal the bank's**, including wrong amounts and debits nobody asked for.
3. **A final answer sooner** than waiting for the bank's file, where the bank makes that possible.
4. **Nobody waits past the deadline** without either their money or a human looking at the case.
5. **Losses are visible and limited.** A loss has an amount, a bank and an open case.
6. **Kind to a sick bank**, across all running copies of the service.

## 5. Not goals

- Choosing the cheapest or fastest bank. All attempts of one payout go to the same bank.
- Batches, lump transfers for many people, other currencies.
- Deciding whether a payment is fraud. That belongs before Nirnay.
- A user interface. The API and its explanation endpoint are enough.
- Real bank connections, real money or real customer data.
- Kubernetes and several data centres.

## 6. Success

Avoiding double payments alone proves little: a system that simply holds the money until the bank's file arrives never pays twice either. That design, called **hold and wait**, is the yardstick.

| # | Measure | Target |
|---|---|---|
| S1 | Double payments with banks that follow their profile | 0 in every seeded run |
| S2 | Difference between our books and the bank's own record, once all files are in | ₹0 in every run, also when the bank lies |
| S3 | Payouts completed and time until certain, against hold and wait | Clearly better for banks that honour an expiry time; never worse for others |
| S4 | Customers still waiting after the deadline while the risk limit has room | 0 |
| S5 | Status checks above the shared limit, with up to 8 copies | 0 |
| S6 | Known mistakes switched on by purpose | All found by the tests |

**S3 decides whether the services get built.** It is measured in a simulation first ([plan](13-implementation-plan.md), milestone M2). If there is no clear gain, the project stops there and says so. **Result:** the gain is clear, with one small price. See the [decision](09-experiments.md#decision-after-m2).

## 7. Risks

| Risk | Answer |
|---|---|
| The gain depends on banks that honour an expiry time | Show results per bank type, including those where Nirnay does not win |
| Fault rates are invented | Publish the seeds and rates, and vary the important ones |
| Too much to finish | The original idea comes first (M1, M2). Later milestones each end in something that runs |
| The problem looks solved by a retry with the same reference | The simulator includes banks that forget references |

## 8. Prior work

"A timeout is not a failure" is well known, and Nirnay does not claim it. Some open-source projects handle parts of this problem well. [nostro](https://github.com/Bartu1025/nostro) never resends an unknown payout and lets the bank statement decide. [BankFlow](https://github.com/NghiaLe224/bankflow) has a recovery worker behind a circuit breaker and a thorough list of reconciliation cases. Comparing amounts, catching unexpected debits and keeping the clock out of the core are ideas shared with the first. Separating "still pending" from "could not ask" is an idea shared with the second. No code was taken from either.

Nirnay's own focus is the combination of four things: rules per bank for when "no" can be trusted, books that correct themselves, refunds in doubt inside a limit, and one shared limit on questions.
