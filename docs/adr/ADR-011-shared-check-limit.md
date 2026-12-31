# ADR-011: Keep the shared check limit in PostgreSQL

**Status:** Accepted · **Date:** 2026-12-31

## Context

All copies of the gateway together must not ask a bank more than, say, 40 times per second. When a bank returns after an outage, thousands of payouts want to ask at once.

## Options

| Option | For | Against |
|---|---|---|
| Limit per copy (total ÷ copies) | No shared state | Wrong whenever the number of copies changes. An idle copy wastes its share |
| Redis counter | Fast, common | One more system whose failure needs an answer, for 40 operations per second |
| One elected copy asks | Exact | Needs leader election, and the hand-over is a risk of its own |
| **One row per bank and second** | Exact in every window. PostgreSQL is there anyway | Every permit is a write |

## Decision

A worker takes a permit with one `INSERT … ON CONFLICT DO UPDATE … WHERE used < allowed`. No permit means waiting for the next second.

The limit is not a fixed number. The [simulation](../09-experiments.md#e3-an-outage) showed that a fixed limit hurts new payouts at a bank that comes back weak. So every row also counts failures, and the first permit of a second sets the limit from the row before: half after many failures, a little more after a full second.

Payments use the same table while a bank is weak. The simulation did not show that this is needed. The experiment with real copies did.

## Consequences

- A crash can waste permits, never exceed the limit.
- A bank that fails often for other reasons gets fewer checks than it could handle. Its files still settle everything.
- Two full seconds can touch. The highest rate over one second of real time is twice the limit, so the limit has to be chosen with that in mind.
- Works for tens of permits per second and bank, not for tens of thousands.

**We would reconsider if** the limit had to be in the thousands per second.
