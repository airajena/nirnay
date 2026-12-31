# 13 · Implementation plan

> In which order Nirnay is built, and when each step is done.

## 1. Rules

1. One milestone at a time. Each ends in something that runs.
2. Tests are written together with the code. A requirement is done when a test proves it.
3. Documents change in the same commit as the code.
4. Commits follow [Conventional Commits](https://www.conventionalcommits.org): `feat(core): …`, `test(sim): …`, `fix(gateway): …`, `perf(payouts): …`, `docs(adr): …`. One commit does one thing, and the build is green after each.
5. The original idea comes first. The reverse order would leave an ordinary payout service if time runs out.

## 2. Milestones

| # | Milestone | Status |
|---|---|---|
| — | Documents | ✅ |
| M0 | Build and CI | ✅ |
| M1 | Core rules | ✅ |
| M2 | Simulation and comparison | ✅ |
| | **Stop and decide** | ✅ [Go on](09-experiments.md#decision-after-m2) |
| M3 | Payout API, books, the one transaction | ✅ |
| M4 | Messages and timers | ✅ |
| M5 | Bank simulator service | ✅ |
| M6 | Gateway | ✅ |
| M7 | Bank files | ✅ |
| M8 | Refunds in doubt and review cases | ✅ |
| M9 | Outages and the shared limit | ✅ |
| M10 | Whole system under random kills | In work: 200 runs |
| M11 | Operations and security | ✅ |
| M12 | Measurements and version 1.0 | |

### M0. Build and CI

Gradle with several modules, formatting, static checks, null checks, CI, secret scan.

**Done when** a badly formatted file, a compiler warning and a possible null error each fail the build (NFR-9).

### M1. Core rules

`nirnay-core`: money, facts, rulings, books, next action, review reasons, bank profile.

**Done when** the three tables of the design are tests, every order of up to five facts passes (NFR-1), and NFR-7 and NFR-8 are enforced by the build.

### M2. Simulation and comparison

`nirnay-sim`: scheduler, banks, Nirnay in memory, the four rivals, the checker, planted mistakes. Experiments E1, E2 and E3.

**Done when** 100,000 seeds pass, all rule mistakes are caught, and the results are in [09](09-experiments.md).

### Stop and decide

Is Nirnay clearly better than hold and wait on banks that honour expiry (S3)? If yes, go on. If not, write down why and stop.

### M3. Payout API, books, the one transaction

Migrations, `POST` and `GET` payouts, explanation, idempotency, API keys, OpenAPI file.

**Done when** FR-1 to FR-5 pass on a real PostgreSQL, including the races on balance and idempotency.

### M4. Messages and timers

Outbox, Kafka, dead messages, timers, fact consumer.

**Done when** killing the service at any point between saving and publishing loses and doubles nothing.

### M5. Bank simulator service

`nirnay-bank` with the behaviour of M2 over HTTP, daily files and the control interface.

**Done when** every fault of [10](10-bank-simulator.md) that needs no other service can be switched on over HTTP and has a test.

### M6. Gateway

Claim, send, status checks, callbacks, a pool per bank.

**Done when** killing the gateway at any point never causes a second call for one attempt (FR-20), and a hanging bank slows nobody else (NFR-6).

### M7. Bank files

Reader, loading, applying rows, absent attempts, unexplained rows.

**Done when** every failure in [07 §2](07-failure-modes.md#2-the-banks-file) has a test.

### M8. Refunds in doubt and review cases

Risk limit, deadline, cases, resolutions.

**Done when** this story runs end to end: sent, silence, refund at the deadline, listed in the file, recovered by a person.

### M9. Outages and the shared limit

Bank state, probes, call windows. Experiments E3 on the real stack, and E4.

### M10. Whole system under random kills

One command that starts everything in Docker. Random kills and network faults with two copies of each service ([test plan §7](08-test-plan.md#7-the-whole-system-under-random-kills-m10)), and a planted mistake that they must find.

**Done when** 200 runs end with books equal to the bank's record (NFR-3).

### M11. Operations and security

Metrics, dashboard, alerts, runbook, game day, security review.

**Done when** every alert has fired on purpose (NFR-12), and the [review](12-security.md#5-review-before-version-10) has no open point.

### M12. Measurements and version 1.0

Load test, final results, README, tag `v1.0.0`.

## 3. If time runs short

Cut in this order: dashboard, load test, `EXPLAIN_ROW`. Never cut the simulation, the comparison with hold and wait, or the planted mistakes.
