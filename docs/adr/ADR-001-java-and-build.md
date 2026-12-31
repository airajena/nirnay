# ADR-001: Java 25 and a strict multi-module Gradle build

**Status:** Accepted · **Date:** 2026-12-31

## Context

The rules must stay free of frameworks, clocks and random numbers (NFR-7). A promise to do so does not last. Mistakes with money should be found by the compiler where possible.

## Options

| Option | For | Against |
|---|---|---|
| **Java 25, Gradle modules, strict checks** | Records, sealed types and complete `switch`es make a missing case a compile error. Modules make a forbidden dependency impossible | Build scripts are code and can grow confusing |
| Java 21, Maven | Most widely used | Custom checks are clumsier. No strong reason to use an older long-term release |
| One module with packages | Simplest | Nothing stops the core from using Spring |

## Decision

Java 25 with Gradle and one module per part. The build fails on compiler warnings, bad formatting, Error Prone findings and possible null errors (JSpecify with NullAway). `nirnay-core` has no dependency at run time, and architecture tests forbid clocks, random numbers, floating point and hash collections there.

## Consequences

- A new kind of fact does not compile until every rule handles it.
- Static checks need internal compiler access and must be updated together with the JDK.
- Contributors need nothing but a JDK. Gradle downloads the right one.

**We would reconsider if** a static check blocks a JDK update for months. It would then be removed, not the update.
