# ADR-012: Money is whole paise

**Status:** Accepted · **Date:** 2026-12-31

## Context

Amounts are added, compared and stored. A rounding error is a wrong balance.

## Options

| Option | For | Against |
|---|---|---|
| `double` | Fast | Cannot represent 0.10 exactly |
| `BigDecimal` | Exact, any scale | `2.0` and `2.00` are not equal. The scale is one more thing to get wrong |
| **`long` paise in a small `Money` type** | Exact, simple, matches `BIGINT` | One currency, no fractions of a paisa |

## Decision

`Money` is a record around a `long`. Additions fail on overflow and never wrap around. The database uses `BIGINT`, and every JSON field ends in `Paise`.

## Consequences

- An amount cannot be mixed up with a count or an ID, because the type differs.
- Interest or exchange rates would need another type. Both are out of scope.

**We would reconsider if** a second currency came into scope.
