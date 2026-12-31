# ADR-010: Outbox, Kafka and repeats that do no harm

**Status:** Accepted · **Date:** 2026-12-31

## Context

A service must change its database and tell the other service. A crash between the two must not lose the message.

## Options

| Option | For | Against |
|---|---|---|
| Send to Kafka after the commit | Little code | A crash in between loses the message for ever |
| Kafka transactions | Exactly once inside Kafka | Does not include PostgreSQL |
| Direct HTTP calls with retries | No Kafka to run | The caller has to store what is left to do, which is an outbox again |
| Change data capture from the outbox table | Low delay, no polling | One more system to run |
| **Outbox table, published by a poller** | Uses only what is there. Easy to look into | A small delay, and messages can repeat |

## Decision

Messages are rows, written in the same transaction as the change. A poller publishes them in order of ID and marks them. Each copy of the service locks the messages it is sending, so the others take different ones. Receivers use unique keys, so a repeat has no effect. Kafka keeps the messages when the receiver is down.

## Consequences

- Delivery is at least once, everywhere and by design. "Exactly once" is only ever said about effects.
- IDs are given out before commit, so a smaller ID can become visible later. The poller asks for "not yet published", never for "ID greater than the last one".
- A receiver repeats a message only while its database is away. Any other error would repeat for ever, so the message goes to the dead topic at once.
- This load does not need Kafka. It buys independence and a place to look at messages.

**We would reconsider if** the delay of the poller mattered.
