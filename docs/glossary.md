# Glossary

| Word | Meaning here |
|---|---|
| **Attempt** | One instruction to one bank to pay one payout, with its own reference. |
| **Bank profile** | The rules for one bank: when its "no" can be trusted, and how often we may ask. |
| **Beneficiary** | The person or company that receives the money. |
| **Case** | See review case. |
| **Decision** | Something we chose to do, such as giving money back. Stored for ever, like a fact. |
| **Doubt** | The state of an attempt whose verdict is `UNKNOWN` or `CONFLICT`. |
| **Expiry** | The time after which the bank must reject a request, if it honours expiry. |
| **Fact** | One piece of evidence about an attempt. Never changed or deleted. |
| **Hold** | Money taken from the customer's balance that has not reached the bank yet. |
| **Hold and wait** | The simplest safe design: keep the money held until the bank's file decides. Our yardstick. |
| **Idempotency key** | A value the client sends with a request, so that repeating the request does nothing new. |
| **In-doubt refund** | Giving the money back at the deadline without knowing whether the bank paid. |
| **Ledger** | The list of all postings. Entries are only added. |
| **Moved** | The money that left the bank for a payout, as far as we know. |
| **Net** | Paid minus returned, according to the bank's files. |
| **Outbox** | A table of outgoing messages, written in the same transaction as the data they describe. |
| **Paise** | A hundredth of a rupee. All amounts are whole paise. |
| **Posting** | A group of ledger entries that belong together and add up to zero. |
| **Provisional** | Paid according to a message, not yet confirmed by a file. |
| **Reconciliation** | Comparing our records with the bank's to find differences. |
| **Review case** | A question that only a person can answer. |
| **Risk** | The account that shows our own money at stake (above zero) or money we owe (below zero). |
| **Ruling** | The rule that decided a verdict. |
| **Seed** | The number that starts a random generator. The same seed gives the same run. |
| **Status check** | Asking the bank what became of an attempt. |
| **Verdict** | What we believe happened to an attempt: `PAID`, `NOT_PAID`, `RETURNED`, `CONFLICT` or `UNKNOWN`. |
| **Wander** | The time a request can spend between us and the bank before the bank handles it. |
