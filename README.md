# Nirnay

**A payment outcome resolver.** A company sends ₹4,000 to a bank and the bank does not answer. Did the money move?

Nirnay (Hindi for "verdict") decides what really happened to an unanswered bank payment, repairs the books when the evidence changes, and does not flood a bank that is already down.

> **Status: early.** The rules, the simulation, the payout service with bank files, refunds and review cases, the gateway with its handling of outages, and the bank simulator work. The rest is being built step by step. See the [plan](docs/13-implementation-plan.md).

## The problem

After silence from a bank, every simple reaction is wrong. Sending again can pay twice. Giving the money back can lose it. Waiting keeps a customer's money stuck. Asking again and again keeps a weak bank down.

Later the bank may send a late success, the same message twice, or a daily file that disagrees with everything before.

## The idea

1. **Facts in, verdict out.** Every message is stored as a fact that never changes. The verdict is computed from all facts together, so order and repeats do not matter.
2. **The books follow the verdict.** Nirnay computes what the books should say and posts only the difference. A changed verdict, a wrong amount or a late return needs no special case.
3. **Each attempt is sent at most once.** A new attempt needs proof that the old one failed. What counts as proof depends on the bank.
4. **Refunds in doubt have a limit.** At the deadline the customer gets the money back, as long as the money at risk for that bank stays inside a fixed limit.
5. **All copies share one limit on questions**, so a bank that comes back is not knocked over again. The limit shrinks when the bank struggles.

## Is it better than something simpler?

The simplest safe design holds the money and waits for the bank's daily file. It never pays twice either. Nirnay has to beat it. In a simulation with 25,000 payouts and an unreliable bank that rejects expired requests:

| | Hold and wait | Nirnay |
|---|---:|---:|
| Paid twice | 0 | 0 |
| Payouts completed | 73.5% | 80.4% |
| Nine in ten outcomes certain after | 26.9 h | 1.8 h |
| Customers still waiting after 30 hours | 2,082 | 0 |

The fault rates are invented and far worse than in reality, so only the comparison means something. With other kinds of banks the gain is smaller, and in one case a simpler design wins. The [experiments](docs/09-experiments.md) show those rows too.

## Try it

You need Git, Docker for the tests on a real PostgreSQL and Kafka, and any JDK from 17 on. Gradle downloads JDK 25 if it is missing.

```bash
./gradlew build                                                    # all checks and tests
./gradlew :nirnay-sim:simulate --args="--seed 42 --bank C"         # one run, event by event
./gradlew :nirnay-sim:simulate --args="--seeds 100000"             # the guarantees, 800,000 runs
./gradlew :nirnay-sim:compare                                      # the comparison
```

## Documents

Start with [docs/00-start-here.md](docs/00-start-here.md). The most useful ones: [design](docs/03-design.md), [failure modes](docs/07-failure-modes.md), [decision records](docs/adr/README.md).

## Not for real money

This is a learning project. Banks, payments and customers are simulated. It is not certified for anything.

## Contributing and licence

See [CONTRIBUTING.md](CONTRIBUTING.md). Licensed under the [Apache License 2.0](LICENSE). Related projects are named in the [product requirements](docs/01-product-requirements.md#8-prior-work).
