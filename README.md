# Nirnay

**A payment outcome resolver.** A company sends ₹4,000 to a bank and the bank does not answer. Did the money move?

Nirnay (Hindi for "verdict") decides what really happened to an unanswered bank payment, repairs the books when the evidence changes, and does not flood a bank that is already down.

> **Status: version 1.0.** Everything in the [plan](docs/13-implementation-plan.md) is built and measured.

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

## Does it hold?

| Question | Answer |
|---|---|
| Do the books match the banks after crashes? | 200 of 200 [runs](docs/08-test-plan.md#7-the-whole-system-under-random-kills-m10) with real services, 2,171 random kills and 1,548 network faults |
| Do the rules hold for every order of events? | 800,000 simulated runs, and every order of up to five facts |
| How much does one laptop accept? | 200 payouts per second with p99 of 11 ms, and up to 800 below 100 ms ([E5](docs/09-experiments.md#e5-load)) |
| What gives up first? | Sending, above about 460 per second. That is our own limit of open calls per bank |

The random kills and the load test also found bugs that no other test had shown: an HTTP client that repeats calls on its own, virtual threads that freeze a whole service, and a foreign key that slows down one busy customer. Each is explained where it was fixed: [test plan](docs/08-test-plan.md#7-the-whole-system-under-random-kills-m10), [ADR-015](docs/adr/ADR-015-platform-threads.md), [E5](docs/09-experiments.md#e5-load).

## Try it

You need Git, Docker for the tests on a real PostgreSQL and Kafka, and any JDK from 17 on. Gradle downloads JDK 25 if it is missing.

Start everything with simulated banks. Docker needs about 3 GB of memory for this:

```bash
./gradlew start
key=$(grep NIRNAY_DEMO_CLIENT_KEY .env | cut -d= -f2)

curl -s http://127.0.0.1:8080/v1/payouts \
  -H "Authorization: Bearer $key" -H "Idempotency-Key: order-1" -H "Content-Type: application/json" \
  -d '{"accountId":"00000000-0000-0000-0000-000000000001","amountPaise":400000,"bankCode":"BANK_C","beneficiaryToken":"ben_1"}'

curl -s http://127.0.0.1:8080/v1/payouts/<id>/explanation -H "Authorization: Bearer $key"
```

The simulated banks lose requests, answer late and forget to answer, so every payout has a different story. Stop with `docker compose down`. A dashboard and alerts are [one command more](docs/11-operations.md).

Tests and simulation:

```bash
./gradlew build                                                    # all checks and tests
./gradlew :nirnay-sim:simulate --args="--seed 42 --bank C"         # one run, event by event
./gradlew :nirnay-sim:simulate --args="--seeds 100000"             # the guarantees, 800,000 runs
./gradlew :nirnay-sim:compare                                      # the comparison
./gradlew :nirnay-system:systemTest                                # the real services under random kills
./gradlew :nirnay-system:loadTest                                  # how many payouts per second it accepts
```

## Documents

Start with [docs/00-start-here.md](docs/00-start-here.md). The most useful ones: [design](docs/03-design.md), [failure modes](docs/07-failure-modes.md), [decision records](docs/adr/README.md).

## Not for real money

This is a learning project. Banks, payments and customers are simulated. It is not certified for anything.

## Contributing and licence

See [CONTRIBUTING.md](CONTRIBUTING.md). Licensed under the [Apache License 2.0](LICENSE). Related projects are named in the [product requirements](docs/01-product-requirements.md#8-prior-work).
