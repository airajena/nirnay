# ADR-013: Plain SQL, no object mapper

**Status:** Accepted · **Date:** 2026-12-31

## Context

The safety of the system lies in a few statements: row locks, conditional updates, `ON CONFLICT`, `SKIP LOCKED`. Their exact form and order matter.

## Options

| Option | For | Against |
|---|---|---|
| JPA with Hibernate | Common, less code for simple reads | Decides itself when and in which order to write. Its cache can show old data after a lock |
| jOOQ | SQL checked by the compiler | Code generation in the build, one more thing to learn |
| **Spring's `JdbcClient`** | The statement in the code is the statement that runs | Mapping by hand. Mistakes show up only in tests |

## Decision

`JdbcClient` with SQL in text blocks, one repository class per group of tables. Every statement is run by a test against a real PostgreSQL.

## Consequences

- A reviewer can read the locking order directly in the code.
- Renaming a column means searching for text. The tests find what was missed.

**We would reconsider if** the number of tables doubled.
