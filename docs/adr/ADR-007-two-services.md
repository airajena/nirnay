# ADR-007: Two services

**Status:** Accepted · **Date:** 2026-12-31

## Context

The system accepts payouts, keeps books, talks to banks, and reads files. How many services should that be?

## Options

| Option | For | Against |
|---|---|---|
| One | Simplest to run. One database, no messages | A hanging bank shares threads and memory with the API. Bank keys sit next to everything else |
| **Two: payouts and gateway** | The risky part is alone, with its own keys, load and failures | Messages between them, and all that comes with messages |
| Three: files apart | Heavy daily work is separate | "File finished" can overtake its last rows, so a new problem appears that one database does not have |
| Five: ledger and resolver apart | Every part scales alone | One decision needs a transaction across several databases |

## Decision

Two. The boundary runs where failures differ: a bank can hang, and the books must not care. Verdict and books change together, so they are never split.

## Consequences

- The API accepts payouts while the gateway or Kafka is down.
- One service would be enough for this load. The split buys isolation, not speed.
- File reading is a module with its own package and can move out later.

**We would reconsider if** file loading slowed down the API in the load test (E5).
