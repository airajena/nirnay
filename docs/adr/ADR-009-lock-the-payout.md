# ADR-009: Lock the payout row first

**Status:** Accepted · **Date:** 2026-12-31

## Context

Two facts for one payout can arrive at the same moment. Each transaction reads all facts and posts a difference. Without protection, both miss the other's fact.

## Options

| Option | For | Against |
|---|---|---|
| `SERIALIZABLE` isolation | The database finds conflicts by itself | Failed transactions must be repeated everywhere, and unrelated payouts can disturb each other |
| Version number on the payout | No waiting | The same repeats, written by hand |
| One Kafka partition per payout | No locks | Only orders messages. Requests, timers and people act as well |
| **`SELECT … FOR UPDATE` on the payout, first** | Easy to reason about. Different payouts never wait for each other | Two transactions for one payout wait |

## Decision

Every change to a payout starts by locking its row, under the default `READ COMMITTED`. Each statement then sees everything committed before it. Further locks are taken in a fixed order: account, then bank risk.

## Consequences

- Nothing slow may happen while the lock is held. No call to a bank or Kafka is made meanwhile. Only the outbox publisher waits for Kafka inside a transaction, and it locks nothing but its own messages.
- Many payouts of one account wait for the account row. That is correct: they compete for the same balance.

**We would reconsider if** the load test showed waiting on accounts as the limit.
