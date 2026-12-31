# 00 · Start here

> A map of the documents: what each one answers, and the order to read them in.

Nirnay is planned before it is built. A design flaw found in a document costs an hour. The same flaw found in code costs days.

| # | Document | What it answers |
|---|---|---|
| 01 | [Product requirements](01-product-requirements.md) | What problem is this, for whom, and what counts as success? |
| 02 | [Requirements](02-requirements.md) | What exactly must the system do, and how well? Every line has an ID and a test. |
| 03 | [Design](03-design.md) | How does it work? **The most important document.** |
| 04 | [API](04-api.md) | What can a client or an operator call? |
| 05 | [Messages and files](05-messages-and-files.md) | What travels over Kafka, to the bank, and in the bank's daily file? |
| 06 | [Data model](06-data-model.md) | What is stored where, and which rules does the database itself enforce? |
| 07 | [Failure modes](07-failure-modes.md) | What can break, and what happens then? |
| 08 | [Test plan](08-test-plan.md) | How do we prove it works? |
| 09 | [Experiments](09-experiments.md) | Is it better than a simpler design? How is that measured fairly? |
| 10 | [Bank simulator](10-bank-simulator.md) | How do the simulated banks misbehave? |
| 11 | [Operations](11-operations.md) | What do we watch, and what do we do when an alert fires? |
| 12 | [Security](12-security.md) | Who could misuse it, and what stops them? |
| 13 | [Implementation plan](13-implementation-plan.md) | In what order is it built, and when is each step done? |
| | [Decision records](adr/README.md) | Why this option and not the other one? |
| | [Glossary](glossary.md) | What does this word mean here? |

**In a hurry?** Read 01, then sections 1 to 5 of 03.

## Rules for these documents

- **One home per fact.** Table definitions live in 06, limits and timings in 02. Other documents link there.
- **Documents and code change in the same commit.** If they disagree, one of them is a bug.
- **A changed decision gets a new decision record.** The old one stays, marked as superseded.
- **A number is either a target or a measurement**, and the text says which. Measurements link to how they were made.
