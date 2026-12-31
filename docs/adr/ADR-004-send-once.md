# ADR-004: Send each attempt at most once, retry only with proof

**Status:** Accepted · **Date:** 2026-12-31

## Context

After silence, sending again is tempting. It is safe only if the bank recognises the repeat.

## Options

| Option | For | Against |
|---|---|---|
| Resend the same reference | Fast. Correct if the bank remembers references long enough | Pays twice if the bank forgets them, and we cannot see that it did |
| Send a new reference after a timeout | Fast | Pays twice whenever the first one arrives |
| **Send once. New attempt only with proof that the old one failed** | Safe whatever the bank does with repeats | Sometimes waits for the file |

## Decision

An attempt is claimed in the database before the call and is never sent again. A new attempt needs proof that every earlier one was not paid: it never left, it can no longer arrive, it is absent from every file that could list it, or the bank declined it.

## Consequences

- "At most once" is a property of one attempt. A payout can still be tried three times.
- A crash between claim and call costs time, not money.
- For a bank that does remember references for good, resending would be faster and equally safe. We accept that.
- A process that freezes after the claim can still send late. Only the bank's expiry check stops that.

**We would reconsider if** a bank guaranteed in its contract how long it remembers references. That could become a profile field.
