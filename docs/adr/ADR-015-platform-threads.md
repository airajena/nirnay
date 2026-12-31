# ADR-015: Platform threads for everything

**Status:** Accepted · **Date:** 2026-12-31

## Context

Both services first ran everything on virtual threads. In 21 of 200 runs under random kills, on machines with four processors, a copy that had just started went silent: no answer, no error, no log line. On a laptop with twelve processors this never happened.

A thread dump of a frozen copy showed the reason. Virtual threads run on a few carrier threads, about one per processor. A virtual thread that waits for a class to be loaded or initialized keeps its carrier. At the start, many threads need the same new classes at once. If waiting threads hold all carriers, the one thread that could finish loading the class gets none. Then nothing moves any more, for ever. Kafka readers make it more likely, because each also keeps a carrier while it waits for messages.

## Options

| Option | For | Against |
|---|---|---|
| Virtual threads, with more carriers | One setting | Makes the freeze rarer, not impossible |
| Virtual threads, only for calls to banks | Cheap waiting where we wait most | The first burst of calls loads classes too |
| Wait for a Java version without this problem | No change | Nobody knows when, and payouts stop until then |
| **Platform threads** | The freeze cannot happen | About a thousand threads if every bank hangs |

## Decision

Platform threads everywhere in `nirnay-payouts` and `nirnay-gateway`. Their number has a limit in every place: requests by the web server, calls by the limit per bank, Kafka readers by the partitions.

## Consequences

- Nothing got slower. Requests are short work in the database, and its 20 connections are the limit there, not threads.
- If all banks hang, the gateway needs up to 1,024 threads, two for each open call. That is some tens of megabytes.
- The simulated bank keeps virtual threads. It holds thousands of hanging calls, and no money depends on it.

**We would reconsider if** a Java version lets virtual threads give up their carrier while classes are loaded, and if we needed far more open calls than now.
