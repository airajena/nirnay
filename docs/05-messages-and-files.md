# 05 · Messages and files

> Everything that travels between the services and the bank. Delivery is at least once everywhere, so every receiver must accept repeats.

## 1. Kafka topics

| Topic | From → to | Key | Contents |
|---|---|---|---|
| `nirnay.bank-commands` | payouts → gateway | attempt ID | `SendPayment`, `StopChecks` |
| `nirnay.bank-facts` | gateway → payouts | attempt ID | `BankFact` |

The keys spread the load. Nothing depends on the order of messages: facts are a set (G4), and a `StopChecks` that arrives before its `SendPayment` is remembered.

Every message has an envelope:

```json
{ "id": "0198f3a2-…", "type": "SendPayment", "version": 1, "occurredAt": "2027-01-10T10:00:00.120Z", "body": { } }
```

A receiver ignores unknown fields and refuses an unknown `type` or `version`. A refused message goes to `<topic>.dead` with the reason and raises an alert. It never blocks the messages behind it. New fields must be optional; anything else needs a new `version`.

### `SendPayment`

| Field | Meaning |
|---|---|
| `payoutId`, `attemptId`, `attemptNumber` | What this is |
| `bankCode` | Where to send it |
| `bankReference` | Our unique reference at the bank |
| `amountPaise`, `beneficiaryToken` | What to pay |
| `sendBefore` | Never send at or after this time |
| `refundDeadline` | Orders the status checks |

### `StopChecks`

`attemptId`. Sent when the verdict no longer needs a status check.

### `BankFact`

| Field | Meaning |
|---|---|
| `attemptId` | Empty if the reference was unknown to the gateway |
| `bankCode`, `bankReference` | As sent by the bank |
| `kind` | `NOT_SENT`, `SUCCESS`, `DECLINED`, `REFUSED`, `NOT_FOUND`, `PENDING`, `TIMEOUT` |
| `source` | `GATEWAY`, `REPLY`, `CALLBACK`, `STATUS_CHECK` |
| `sourceKey` | The same message twice has the same key. See below |
| `askedAt` | When a status check started. Decides whether `NOT_FOUND` is final |
| `bankTime`, `observedAt` | The bank's time, and ours |
| `detail` | The bank's reason code, without personal data |

| Source | `sourceKey` |
|---|---|
| `GATEWAY` | `expired` |
| `REPLY` | `reply` |
| `CALLBACK` | The bank's message ID |
| `STATUS_CHECK` | `check-1`, `check-2`, `check-3` |

`nirnay-payouts` turns `NOT_FOUND` into the fact `NOT_FOUND_FINAL` or into a history entry, using the attempt's profile version.

## 2. The bank's API

This is what `nirnay-bank` offers. Every call needs `Authorization: Bearer <key>`. One key allows payments and status checks, another one only files. All banks use the same format, because translating formats is not the point of this project.

| Call | Answer |
|---|---|
| `POST /banks/{code}/payments` with `reference`, `amountPaise`, `beneficiary`, `validUntil` | `200` with `status` `PAID`, `DECLINED`, `REFUSED` or `PENDING`, or no answer at all |
| `GET /banks/{code}/payments/{reference}` | `200` with the same body, or `404` with `status` `NOT_FOUND` |
| `GET /banks/{code}/files/{date}` | The daily file, or `404` if it is not ready |

A `4xx` other than a clear decline, any `5xx`, a broken body and a timeout all mean the same: **we do not know.** Only a complete, valid answer about our own reference becomes a fact. A plain `404` is not enough: a proxy or a wrong address answers like that too, and "not found" can be a proof.

## 3. The daily file

Plain text, UTF-8, one record per line, fields separated by `|`.

```
H|1|BANK_C|2027-01-10
R|1|nir-0198f3a2-1|DEBIT|400000|2027-01-10T10:00:03+05:30
R|2|nir-0198f3a2-1|CREDIT|400000|2027-01-10T18:40:00+05:30
R|3|FEE-2027-01|DEBIT|1500|2027-01-10T23:00:00+05:30
T|3|401500|400000
```

| Record | Fields |
|---|---|
| `H` header | Format version, bank code, date |
| `R` row | Row number, reference, `DEBIT` or `CREDIT`, paise, bank time |
| `T` trailer | Number of rows, sum of debits, sum of credits |

A file is rejected as a whole if: the header does not match what we asked for, row numbers have gaps or repeats, a field is broken, an amount is not positive, the trailer is missing, or the trailer does not match. Nothing is loaded from a rejected file.

`nirnay-payouts` asks every minute for the files it is missing: every bank, every day since its first attempt, up to yesterday. The file of today is never asked for, because it cannot be complete. A `404`, a broken download and a rejected file all mean that it asks again a minute later. A loaded file is compared with the offered one every six hours for two days, to notice when a bank replaces it.

A `DEBIT` with our reference becomes `SETTLED`. A `CREDIT` becomes `RETURNED`.

## 4. Callbacks

```http
POST /callbacks/BANK_C
X-Bank-Signature: t=1799555403,v1=5f8c…

{ "messageId": "c-88121", "reference": "nir-0198f3a2-1", "status": "PAID", "bankTime": "2027-01-10T10:00:03+05:30" }
```

- `v1` is HMAC-SHA256 over `t`, a dot and the raw body, with the secret of that bank. The comparison takes constant time.
- `t` must be within five minutes of our clock. A repeat inside that time is harmless, because the message ID is the source key.
- The gateway answers `204` only after the fact is stored. Otherwise the bank should try again.
- A wrong signature gives `401`, and nothing is stored.
- `NOT_FOUND` is refused here. It counts from the moment of our question, and a callback has no question.
