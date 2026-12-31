# Decision records

One short file per decision that would be hard to change or surprising to a reader. Each says what we chose, what else was possible, what it costs, and what would make us change our mind.

| # | Decision | Status |
|---|---|---|
| [001](ADR-001-java-and-build.md) | Java 25 and a strict multi-module Gradle build | Accepted |
| [002](ADR-002-facts-in-verdict-out.md) | Store facts and compute the verdict, instead of a state machine | Accepted |
| [003](ADR-003-books-follow-the-verdict.md) | Post the difference to computed target books | Accepted |
| [004](ADR-004-send-once.md) | Send each attempt at most once, retry only with proof | Accepted |
| [005](ADR-005-bank-profiles.md) | Bank differences are versioned data | Accepted |
| [006](ADR-006-refund-in-doubt.md) | Refund in doubt inside a limit that equals the open risk | Accepted |
| [007](ADR-007-two-services.md) | Two services | Accepted |
| [008](ADR-008-files-all-or-nothing.md) | Load bank files as a whole, inside the payout service | Accepted |
| [009](ADR-009-lock-the-payout.md) | Lock the payout row first | Accepted |
| [010](ADR-010-outbox-and-kafka.md) | Outbox, Kafka and repeats that do no harm | Accepted |
| [011](ADR-011-shared-check-limit.md) | Keep the shared check limit in PostgreSQL | Accepted |
| [012](ADR-012-money-as-paise.md) | Money is whole paise | Accepted |
| [013](ADR-013-plain-sql.md) | Plain SQL, no object mapper | Accepted |
| [014](ADR-014-simulation-first.md) | Test the idea in a deterministic simulation before building services | Accepted |
| [015](ADR-015-platform-threads.md) | Platform threads for everything, because virtual ones can freeze a service | Accepted |

**Changing a decision:** write a new record that supersedes the old one, and change only the status line of the old one.
