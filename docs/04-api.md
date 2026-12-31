# 04 · API

> What clients and operators can call on `nirnay-payouts`. The bank callback on `nirnay-gateway` is in [05](05-messages-and-files.md#4-callbacks). The exact contract is the [OpenAPI file](../nirnay-payouts/src/main/resources/openapi.yaml). The tests compare every answer of the service with it.

## 1. Conventions

- JSON over HTTP. Field names use `camelCase`. Times are ISO 8601 with an offset.
- Money is a whole number of paise, in fields that end in `Paise`.
- `Authorization: Bearer <api key>` on every call. Keys have a role: `CLIENT` or `OPERATOR`.
- A client sees only its own payouts. For any other ID the answer is `404`, so IDs reveal nothing.
- Unknown fields in a request are refused with `400`. A misspelled field must not be ignored when money is involved.
- Errors follow RFC 9457 (`application/problem+json`) with a stable `code`.

## 2. Endpoints

| Method and path | Role | Purpose |
|---|---|---|
| `POST /v1/payouts` | client | Request a payout |
| `GET /v1/payouts/{id}` | client | Current status |
| `GET /v1/payouts/{id}/explanation` | client, operator | Why it has this status |
| `GET /v1/review-cases?status=open&cursor=…` | operator | What needs a person |
| `GET /v1/review-cases/{id}` | operator | One case |
| `POST /v1/review-cases/{id}/resolutions` | operator | Act on a case |

### Request a payout

```http
POST /v1/payouts
Idempotency-Key: 7d2f0c1e-order-1841
Content-Type: application/json

{
  "accountId": "5b0c3f5e-8a53-4b0e-9d5e-0b6f3f3f1c11",
  "amountPaise": 400000,
  "bankCode": "BANK_C",
  "beneficiaryToken": "ben_9f31c2"
}
```

`202 Accepted`, with `Location: /v1/payouts/{id}`:

```json
{ "id": "0198f3a2-…", "status": "PROCESSING", "provisional": true, "amountPaise": 400000, "createdAt": "2027-01-10T10:00:00+05:30" }
```

The money is already held when this answer is sent. `202` promises that the payout will be worked on, not that it will succeed.

### Status

| Status | Meaning for the client |
|---|---|
| `PROCESSING` | Not known yet. The money is held |
| `PAID` | Paid. While `provisional` is `true`, a file has not confirmed it |
| `FAILED` | Not paid. The money is back in the balance |
| `RETURNED` | Paid, then returned by the bank. The money is back in the balance |
| `REFUNDED` | The money is back in the balance because the deadline passed. We did not know the outcome at that time |
| `IN_REVIEW` | A person is working on it. The money is held |

A client should treat `PAID` with `provisional: true` as paid for display, and wait for `false` before it does something that cannot be undone.

### Explanation

```json
{
  "id": "0198f3a2-…",
  "status": "REFUNDED",
  "provisional": false,
  "attempts": [
    {
      "number": 1,
      "verdict": "PAID",
      "ruling": "FILE_SHOWS_PAYMENT",
      "because": "The bank's file lists the payment.",
      "history": [
        { "at": "2027-01-10T10:00:05+05:30", "what": "TIMEOUT", "proves": "nothing" },
        { "at": "2027-01-10T10:01:35+05:30", "what": "NOT_FOUND", "proves": "nothing, the request could still arrive" },
        { "at": "2027-01-11T20:00:00+05:30", "what": "SETTLED", "amountPaise": 400000, "proves": "paid" }
      ]
    }
  ],
  "decisions": [
    { "at": "2027-01-11T16:00:00+05:30", "what": "GIVEN_BACK", "amountPaise": 400000, "by": "refund deadline, outcome unknown" }
  ],
  "books": { "customer": 0, "hold": 0, "bank": -400000, "loss": 0, "risk": 400000 },
  "openCase": { "id": 17, "reasons": ["MONEY_AT_RISK"] }
}
```

`books`, `openCase` and names of people are shown to operators only.

### Act on a case

```json
{ "action": "RECOVER", "amountPaise": 400000, "note": "Agreed with the customer by phone" }
```

| Action | Allowed when | Effect |
|---|---|---|
| `CONFIRM_NOT_PAID` | Reason is `NO_FILE_WILL_SETTLE_IT` | Adds the fact `CONFIRMED_NOT_PAID` |
| `RECOVER` | `MONEY_AT_RISK`, and the balance is high enough | Takes money from the customer's balance |
| `WRITE_OFF` | `MONEY_AT_RISK` | Accepts the loss |
| `PAY_CUSTOMER` | `MONEY_OWED` | Adds money to the customer's balance |
| `EXPLAIN_ROW` | The case belongs to a file row | Books the row as a cost |

The amount can be a part of the open amount, never more. The person is taken from the API key, not from the request. An `Idempotency-Key` is required here too. The case closes when its reason is gone.

`DEADLINE_MISSED` has no action. The money is still held, and the next evidence settles it or uses room that became free in the meantime. The case tells people that a customer is waiting.

The answer, and also the answer of `GET /v1/review-cases/{id}`:

```json
{
  "id": 17,
  "payoutId": "0198f3a2-…",
  "bankCode": "BANK_C",
  "reasons": ["MONEY_AT_RISK"],
  "openPaise": 250000,
  "openedAt": "2027-01-11T20:00:00+05:30",
  "resolutions": [
    { "at": "2027-01-12T11:05:00+05:30", "action": "RECOVER", "amountPaise": 150000, "note": "Agreed by phone", "by": "asha" }
  ]
}
```

A case about a file row has `fileRow` with `fileDate`, `rowNumber` and `reference` instead of `payoutId`. The list returns `items`, the oldest first and up to 50, and a `nextCursor` if there are more.

## 3. Errors

| Status | `code` | When |
|---|---|---|
| 400 | `INVALID_REQUEST` | Missing, unknown or badly formed field, or no `Idempotency-Key` |
| 401 | `UNAUTHENTICATED` | Missing or unknown key |
| 403 | `FORBIDDEN` | The key has the wrong role |
| 404 | `NOT_FOUND` | No such object, or not yours |
| 409 | `INSUFFICIENT_BALANCE` | The payout is larger than the available balance |
| 409 | `NOT_ALLOWED_NOW` | The action does not fit the case, or not any more |
| 422 | `IDEMPOTENCY_KEY_REUSED` | Same key, different body |
| 503 | `UNAVAILABLE` | The database cannot be reached. Safe to repeat with the same key |

## 4. Idempotency

The key belongs to the client and is stored with a SHA-256 hash of the parsed request, in the same transaction as the payout. The same key and request always return the same payout with its **current** status. Two equal requests at the same moment create one payout: the unique key lets one through, and the other reads the result. Keys are kept as long as the payout. For actions on a case, the key belongs to the case.
