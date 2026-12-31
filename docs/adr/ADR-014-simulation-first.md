# ADR-014: Test the idea in a deterministic simulation before building services

**Status:** Accepted · **Date:** 2026-12-31

## Context

The dangerous histories are rare combinations: a crash, then a late arrival, then a file that disagrees. Tests with real services reach them seldom and cannot repeat them. Also, nobody knows yet whether the design is better than a simpler one.

## Options

| Option | For | Against |
|---|---|---|
| Services first, chaos tests at the end | Something to show early | A flaw in the idea shows up last. Failures are hard to repeat |
| Prove the rules formally | Strongest claim | Checks a second description of the rules, not the code that runs |
| **A single-thread simulation around the real rules** | Millions of simulated hours per minute. A seed repeats any failure exactly | Says nothing about SQL, locks or Kafka |

## Decision

`nirnay-sim` runs `nirnay-core` against simulated banks with its own clock and one seeded random generator. It also contains the rival designs, so that they are compared under the same faults. The services are built only if the comparison is worth it.

## Consequences

- The project can end early with an honest negative result.
- Locks, SQL and networks need their own tests with real containers.
- Bank behaviour is written twice, for the simulation and for the service. Both follow one [specification](../10-bank-simulator.md).

**We would reconsider if** the simulation kept missing bugs that the full stack finds.
