# ADR-003: Post the difference to computed target books

**Status:** Accepted · **Date:** 2026-12-31

## Context

A verdict can change after money was booked: a payment is returned, a refund turns out to be wrong, a file shows another amount.

## Options

| Option | For | Against |
|---|---|---|
| A posting per event ("on return, credit X") | Familiar to accountants | Every pair of old and new situation needs its own correction. Forgotten pairs lose money silently |
| Change old entries | Simple books | Destroys the history |
| **Compute what the books should say, post the difference** | One formula for every history. Posting twice changes nothing | A reader has to understand the formula |

## Decision

`target(facts, decisions) - current = posting`. Entries are only added. What people decide about a loss is part of the input, so a later message cannot undo it.

## Consequences

- There is no code for "success after refund". The formula covers it.
- The entries always add up to zero. That is no proof of anything, so the tests compare with the bank's own record.
- A mistake in the formula affects every payout. That is why it is tested for every order and by mutation testing.

**We would reconsider if** fees, taxes or partial payments made the formula hard to explain in one table.
