# ADR-005: Bank differences are versioned data

**Status:** Accepted · **Date:** 2026-12-31

## Context

"Not found" from one bank is proof, and from another it means nothing. The safe waiting times differ too.

## Options

| Option | For | Against |
|---|---|---|
| Code per bank | Any behaviour is possible | Rules are scattered. A new bank needs a release |
| One rule for the most careless bank | Simple and safe | Every payout is as slow as at the worst bank |
| **A profile row per bank, with versions** | The rules stay in one place. The difference is visible and testable | Only behaviour we thought of can be described |

## Decision

A profile answers a fixed list of questions. Profiles are never updated; a change is a new version. An attempt keeps the version it was sent with, and "is this not-found final?" is answered once and stored.

## Consequences

- Changing a profile never changes an old verdict.
- A wrong profile is dangerous: it can cause double payments. A new version therefore needs evidence, and the first version of a new bank should trust nothing.

**We would reconsider if** a bank needed rules that differ by amount or time of day.
