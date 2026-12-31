# ADR-002: Store facts and compute the verdict, instead of a state machine

**Status:** Accepted · **Date:** 2026-12-31

## Context

Evidence about a payment arrives late, twice, out of order, and sometimes contradicts itself.

## Options

| Option | For | Against |
|---|---|---|
| State machine | Well known, easy to draw | Every unexpected order needs a new arrow. "Final" states are wrong when a file later disagrees |
| Last message wins | Trivial | A late, old message overwrites the truth |
| **Facts and a function** | A function over a set has no order. Old verdicts can be explained and recomputed | All facts are read each time. The current state is not one obvious column |
| Full event sourcing | The same, for the whole system | Projections, versions and replays for parts that do not need them |

## Decision

Messages are stored as facts that never change. The verdict is a pure function of the set of facts. Decisions we take ourselves are stored the same way, because they are inputs too.

The payout row keeps a copy of the status for fast reads. It is never an input.

## Consequences

- Repeats and wrong order need no code.
- The rules can be tested for every order.
- The explanation endpoint only has to show the stored facts and the rule that matched.
- Changing a rule changes what old facts mean. Payouts are evaluated again only when something new arrives, so a rule change needs a plan for open payouts.

**We would reconsider if** a payout had thousands of facts. It has a handful.
