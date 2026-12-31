# 12 · Security

> Who could misuse Nirnay, and what stops them. All data in this project is fake. The design still treats it as real.

## 1. What is worth protecting

The keys that move money at a bank, the callbacks we believe, customer balances, and the history that proves what happened.

## 2. Threats

| Threat | What it would do | Protection |
|---|---|---|
| Forged "paid" callback | Goods are released without payment | HMAC signature per bank, timestamp, constant-time comparison |
| Forged "declined" callback | We pay a second time | The same |
| Replayed callback | Counts twice | Five-minute window and a unique message ID |
| Client reads or uses someone else's account | Leaks or steals money | Every query includes the client from the API key. Foreign IDs give `404` |
| Repeated or changed request | Second payout | Idempotency key with a hash of the request |
| Operator helps themselves | Quiet write-offs | The person comes from the API key, every action is stored for good, and an amount can never be above the open amount |
| Someone changes history | Hides a loss | The application has no right to update or delete facts, decisions or entries |
| Stolen database copy | Exposes API keys and account numbers | API keys are stored as SHA-256 of 256 random bits. Only beneficiary tokens are stored |
| Harmful file | Wrong bookings, memory full | Strict format, limits for line length and rows, reading as a stream |
| Huge request | Memory full | API and callbacks take at most 16 KB, and only with a known length |
| Flood of requests | Service down | Connection limits and timeouts. No limit per client, see §6 |
| Client reads our metrics | Learns how much money is at risk | Metrics are on another port, which is not published |

## 3. Secrets

- Only `nirnay-gateway` has keys that can move money. `nirnay-payouts` has a key that can only read files.
- Secrets come from environment variables. `.env` is ignored by Git, and `.env.example` has names without values.
- A secret scan runs over the whole history in CI.

## 4. Network

In the provided setup ([compose.yaml](../compose.yaml)), only the API port is published, and only on `127.0.0.1`. The services run without root, without extra rights and with a read-only file system. `./gradlew start` writes random secrets to `.env`. PostgreSQL, Kafka and the simulator's control interface stay inside the container network.

## 5. Review before version 1.0

Done on 31 December 2026, against the table above.

| Looked at | Result |
|---|---|
| Every endpoint: key, role, foreign IDs | Fine. Unknown paths need a key too |
| Every SQL statement | Fine. Values are always parameters |
| Request sizes | **Fixed.** The API had no limit, though this document promised one |
| Health and metrics | **Fixed.** They moved to a port of their own |
| Logs of the 200 runs under random kills | No key, secret, password or beneficiary token. Checked by the test in every run |
| 83 libraries against the public database of known holes | **Fixed.** Kafka brought old versions of two compression libraries, `snappy-java` and `lz4-java`. We do not use them, and they are raised now |
| Containers | No root, no extra rights, read-only file system, only the API published, and only on this computer |
| Whole Git history | No secret |

## 6. Not done

- No second approver for write-offs. Real companies need one.
- No encryption between the containers.
- No rate limit per client.
- Nirnay is not certified for anything. Its limits are modelled on public rules, and it must not be called compliant.
