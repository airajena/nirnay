# 08 · Test plan

> How we prove that Nirnay keeps its guarantees, and how we make sure the tests themselves are good.

## 1. Levels

| Level | Question | Tool | Runs |
|---|---|---|---|
| Rules | Is every combination right? | JUnit, every subset and order | Every build, seconds |
| Properties | Does it hold for payouts nobody thought of? | jqwik | Every build |
| Simulation | Does it hold in long, strange histories? | Own single-thread scheduler | 10,000 seeds per build, 100,000 on demand |
| Database | Do the SQL, constraints and locks work? | Testcontainers | Every build |
| Races | Do two copies fight correctly? | Testcontainers, many threads | Every build |
| Contract | Does the service match its API description? | OpenAPI file | Every build |
| Full stack | Does it survive kills and network faults? | Real processes, own network links (§7) | 10 runs in CI, 200 on demand |

## 2. Independence

A checker that shares code with the thing it checks can be wrong in the same way. Therefore:

- The simulation and full-stack checkers read only **the bank's own record** and **the ledger**. They use no rule of `nirnay-core`, only its types for money and account names. An architecture test enforces this.
- Expected values in rule tests are written by hand from the tables in the [design](03-design.md), not computed.

## 3. Rules (M1)

1. Each row of the verdict table, and each pair of neighbouring rows, to prove the priority.
2. Each row of the books table for ₹4,000.
3. Each row of the next-action table.
4. **Every order:** all subsets of up to five facts and decisions, in every order. Posting step by step must end with the same books as evaluating once, and the used risk must match (NFR-1).
5. Properties with up to three attempts and random amounts:
   - postings always add up to zero;
   - applying anything twice posts nothing;
   - a new attempt is suggested only if every attempt is proven not paid;
   - when all evidence is in, the payout is finished or has a review reason (G7).

## 4. Simulation (M2)

One thread, one random generator, one queue of future events. Time jumps from event to event, so two simulated days take a fraction of a millisecond. The same seed always gives the same run. Banks misbehave as described in [10](10-bank-simulator.md). Crashes are possible at every step.

After each run the checker verifies G1 to G7. A failure prints the seed, and `./gradlew :nirnay-sim:simulate --args="--seed 42"` repeats it with a full event log. A seed that found a real bug stays in the build as a test.

## 5. Planted mistakes

A test suite that never fails proves nothing. Each known mistake can be switched on, and the suite must catch it:

| Mistake | Breaks | Tested since |
|---|---|---|
| Trust an early "not found" | G1 | M2 |
| Treat a cut-off file as complete | G1 | M2 |
| Book the requested amount, not the one in the file | G2 | M2 |
| Post a recovery outside the formula | G3 | M2 |
| Never open a case for a conflict without a file | G7 | M2 |
| Resend after a crash between claim and call | G1 | M2 |
| Read the risk limit first, then add to it | G6 | M2 |
| Ask until there is an answer, or before 90 seconds have passed | G5 | M2 |
| Count a status check after making it | G5 | M9 |
| Send again after a crash, on the real stack | FR-20 | M10 |
| Skip the payout lock | G2 | M3 |

Mistakes in the rules are planted through a test-only strategy, never through a switch in production code. In addition, a mutation test changes the compiled core automatically and counts how many changes the tests notice (NFR-8).

## 6. Races (M3 to M9)

| Race | Must hold |
|---|---|
| Two equal requests at once | One payout |
| 50 payouts against a balance for 10 | Exactly 10 succeed |
| 100 refunds against one risk limit | Never above the limit |
| Two gateways, one attempt | One call at the bank |
| Eight gateways, one check limit | Never above the limit |
| A file loads while the absence query runs | No false absence |

Races are started together from a barrier and repeated many times. A test never waits a fixed time for something to happen; it waits for a condition with an upper limit.

## 7. The whole system under random kills (M10)

`nirnay-system` starts the real services as separate programs: two copies of `nirnay-payouts`, two of `nirnay-gateway`, and the simulated banks. One run:

1. Twelve customers request 60 payouts at four kinds of banks. Each repeats a request until there is an answer, and one in five asks again afterwards. Some cannot afford all their orders.
2. Meanwhile, every 0.3 to 1.5 seconds, something breaks: a copy is killed without warning, both copies of a service are killed, all connections of one network link are cut, or the link stalls for up to three seconds. The links lie between the services and the database, the bank, the callbacks and the clients.
3. The days of the banks are ended by hand, some while things still break. Then the chaos stops, the files are applied, and an operator closes every case through the API.
4. A service that cannot reach its database while it starts ends itself. As in production, somebody starts it again.
5. The checker compares the ledger with the banks' own record: G1, G2, G3, G6, G7, at most one payment and three checks per attempt, one payout per order, and every balance. No log may contain a secret.

Hours become seconds. The banks live 7200 times faster, and our own waiting times are shortened by settings. So the first check after 90 seconds is not checked here, but in the simulation and in the tests of the gateway.

- **Processes instead of containers.** A kill is the same for both, and a run needs 30 seconds and less than 1.5 GB of memory.
- **Our own network links instead of Toxiproxy.** They are 150 lines that cut, stall and spread connections, and they need no container either. Kafka is not behind such a link, because clients connect to the address that Kafka tells them. Kafka's own outages are tested in M4.
- **The same seed gives a similar run, not the same one**, because real services have their own timing. The logs of every run stay in `nirnay-system/build/system-logs`.

```bash
./gradlew :nirnay-system:systemTest -Pruns=200 -Pseed=100
```

**Result for version 1.0:** 200 of 200 runs ended with books equal to the banks' record. Seeds 100 to 299, 2,171 kills, 1,548 network faults, 71 cases closed by the operator, on 31 December 2026 with commit `ca40013`. The workflow [many-random-kills.yml](../.github/workflows/many-random-kills.yml) repeats it in ten parallel jobs.

**What it found in the services:**

- The HTTP client of the JDK repeats a `GET` on its own when a connection breaks, and that cannot be turned off. One attempt was checked four times, and the extra call was in no limit. The gateway now uses a client that never repeats a call.
- Virtual threads could freeze a copy for ever just after its start, on machines with few processors. Both services now use platform threads ([ADR-015](adr/ADR-015-platform-threads.md)).

**What it found in the test itself:** an earlier round of 200 had two failures of its own making: the books were compared before the last bank file was applied, and an outgoing connection had taken the port of a service. No run ever ended with wrong books because of the services.

The same module holds the [game day](11-operations.md#5-game-day), which fires every alert.

## 8. What each build enforces

Formatting, compiler warnings as errors, Error Prone, null checks, architecture rules of the core, all tests above in their build size, core coverage and mutation score, and a secret scan. CI runs on Linux; the core and the simulation also run on Windows and macOS.
