# ADR-006: Refund in doubt inside a limit that equals the open risk

**Status:** Accepted · **Date:** 2026-12-31

## Context

At the deadline the outcome can still be unknown. Holding on breaks a promise to the customer. Refunding can lose the money.

## Options

| Option | For | Against |
|---|---|---|
| Never refund in doubt | No loss | Customers wait for an unknown time, worst during an outage |
| Always refund at the deadline | Simple promise | One bad day at one bank can lose any amount |
| **Refund while a limit per bank has room** | Promise kept in normal times, loss has a ceiling | Needs a number that the business must choose |

## Decision

Each bank has a limit. The used part is always the sum of all positive risk balances of that bank and moves in the same transaction as the books. A refund locks the row of the limit, checks for room and books in one transaction. A limit of zero switches the feature off.

## Consequences

- Real, unsolved losses use up the limit as well. Automatic refunds stop until people have dealt with them. This is wanted.
- Room is freed by itself when proof arrives, or when a loss is recovered or written off.
- The limit row is a point of contention, but only payouts with risk touch it.

**We would reconsider if** refunds in doubt became frequent. That would point to a wrong deadline or a bank to leave.
