# ADR-008: Load bank files as a whole, inside the payout service

**Status:** Accepted · **Date:** 2026-12-31

## Context

"This payment is not in the file" allows a new payment. If the file was incomplete, that pays twice.

## Options

| Option | For | Against |
|---|---|---|
| Handle rows as they are read | Little memory, quick start | Half a file looks like a whole one after a crash |
| Count applied rows, act when the count is right | Works across services | Two workers that apply the last two rows together can each see one missing, and nobody acts |
| **Load all rows in one transaction, look for absences with a repeated query** | A file is visible completely or not at all. No event can be missed | One larger transaction per file |

## Decision

Rows and header are written in one transaction after the trailer was checked. Applying rows to payouts happens afterwards, in small steps that can be repeated. Absences are found by a timer that queries the raw rows.

## Consequences

- Absence is noticed up to a minute late. Compared with a day of waiting, this does not matter.
- A file of a million rows is one long transaction. It only inserts, so it blocks nobody.

**We would reconsider if** files became too large for one transaction. A staging table with a final switch would be next.
