# 06 · Data model

> The tables of both services, and the rules that PostgreSQL enforces by itself. The [migrations](../nirnay-payouts/src/main/resources/db/migration) are the source of truth. This page explains them, and shows the tables as they will be in version 1.0. Tables arrive with the milestone that needs them.

Money is always whole paise in a `BIGINT` ([ADR-012](adr/ADR-012-money-as-paise.md)). IDs are UUIDs of version 7, which grow with time and keep indexes compact.

## 1. nirnay-payouts

```sql
CREATE TABLE account (
  id              UUID PRIMARY KEY,
  client_id       TEXT NOT NULL,
  available_paise BIGINT NOT NULL CHECK (available_paise >= 0)
);

CREATE TABLE bank_profile (                    -- never updated; a change is a new version
  bank_code            TEXT NOT NULL,
  version              INT NOT NULL,
  honours_expiry       BOOLEAN NOT NULL,
  send_valid_for       INTERVAL NOT NULL,      -- sets attempt.send_before
  not_found_margin     INTERVAL NOT NULL,
  max_wander           INTERVAL NOT NULL,      -- sets attempt.listed_until
  PRIMARY KEY (bank_code, version)
);

CREATE TABLE bank_risk (
  bank_code   TEXT PRIMARY KEY,
  used_paise  BIGINT NOT NULL DEFAULT 0 CHECK (used_paise >= 0),
  limit_paise BIGINT NOT NULL CHECK (limit_paise >= 0)      -- 0: never refund in doubt
);

CREATE TABLE payout (
  id                UUID PRIMARY KEY,
  client_id         TEXT NOT NULL,
  idempotency_key   TEXT NOT NULL,
  request_hash      BYTEA NOT NULL,
  account_id        UUID NOT NULL REFERENCES account,
  bank_code         TEXT NOT NULL REFERENCES bank_risk,
  amount_paise      BIGINT NOT NULL CHECK (amount_paise > 0),
  beneficiary_token TEXT NOT NULL,
  status            TEXT NOT NULL,             -- a copy of the evaluation, for fast reads
  provisional       BOOLEAN NOT NULL,
  refund_deadline   TIMESTAMPTZ NOT NULL,
  created_at        TIMESTAMPTZ NOT NULL,
  UNIQUE (client_id, idempotency_key),
  UNIQUE (id, bank_code)
);

CREATE TABLE attempt (
  id              UUID PRIMARY KEY,
  payout_id       UUID NOT NULL,
  number          INT NOT NULL CHECK (number BETWEEN 1 AND 3),
  bank_code       TEXT NOT NULL,
  profile_version INT NOT NULL,
  bank_reference  TEXT NOT NULL,
  send_before     TIMESTAMPTZ NOT NULL,
  listed_from     DATE NOT NULL,               -- first and last file that could list it
  listed_until    DATE NOT NULL CHECK (listed_until >= listed_from),
  file_proof_at   TIMESTAMPTZ,                 -- set when a file row or ABSENT is applied
  created_at      TIMESTAMPTZ NOT NULL,
  UNIQUE (payout_id, number),
  UNIQUE (bank_code, bank_reference),
  FOREIGN KEY (payout_id, bank_code) REFERENCES payout (id, bank_code),
  FOREIGN KEY (bank_code, profile_version) REFERENCES bank_profile
);
CREATE INDEX attempt_without_file_proof ON attempt (listed_until) WHERE file_proof_at IS NULL;

CREATE TABLE fact (                            -- proofs and history
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  attempt_id   UUID NOT NULL REFERENCES attempt,
  kind         TEXT NOT NULL,
  amount_paise BIGINT CHECK (amount_paise > 0),
  source       TEXT NOT NULL,
  source_key   TEXT NOT NULL,                  -- the same message twice has the same key
  asked_at     TIMESTAMPTZ,
  bank_time    TIMESTAMPTZ,
  recorded_by  TEXT,                           -- a person, for CONFIRMED_NOT_PAID
  received_at  TIMESTAMPTZ NOT NULL,
  UNIQUE (attempt_id, source, source_key),
  CHECK ((kind IN ('SETTLED', 'RETURNED')) = (amount_paise IS NOT NULL)),
  CHECK ((kind = 'CONFIRMED_NOT_PAID') = (recorded_by IS NOT NULL))
);

CREATE TABLE decision (
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  payout_id    UUID NOT NULL REFERENCES payout,
  kind         TEXT NOT NULL CHECK (kind IN ('GIVEN_BACK', 'RECOVERED', 'WRITTEN_OFF')),
  amount_paise BIGINT NOT NULL CHECK (amount_paise <> 0),   -- RECOVERED below 0: paid to the customer
  request_key  TEXT NOT NULL,
  decided_by   TEXT NOT NULL,                  -- a person, or the rule that decided
  note         TEXT,
  decided_at   TIMESTAMPTZ NOT NULL,
  UNIQUE (payout_id, request_key),
  CHECK (kind = 'RECOVERED' OR amount_paise > 0)
);
CREATE UNIQUE INDEX decision_given_back_once ON decision (payout_id) WHERE kind = 'GIVEN_BACK';

CREATE TABLE bank_file (
  bank_code     TEXT NOT NULL REFERENCES bank_risk,
  file_date     DATE NOT NULL,
  sha256        BYTEA NOT NULL,
  row_count     INT NOT NULL,
  debits_paise  BIGINT NOT NULL,
  credits_paise BIGINT NOT NULL,
  loaded_at     TIMESTAMPTZ NOT NULL,
  checked_at    TIMESTAMPTZ NOT NULL,          -- last look whether the bank still offers the same file
  PRIMARY KEY (bank_code, file_date)
);

CREATE TABLE bank_file_row (
  bank_code      TEXT NOT NULL,
  file_date      DATE NOT NULL,
  row_number     INT NOT NULL,
  bank_reference TEXT NOT NULL,
  direction      TEXT NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
  amount_paise   BIGINT NOT NULL CHECK (amount_paise > 0),
  bank_time      TIMESTAMPTZ NOT NULL,
  applied_at     TIMESTAMPTZ,                  -- set together with what follows from the row
  PRIMARY KEY (bank_code, file_date, row_number),
  FOREIGN KEY (bank_code, file_date) REFERENCES bank_file
);
CREATE INDEX bank_file_row_reference ON bank_file_row (bank_code, bank_reference);
CREATE INDEX bank_file_row_to_apply ON bank_file_row (bank_code, file_date) WHERE applied_at IS NULL;

CREATE TABLE ledger_entry (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  posting_id  UUID NOT NULL,
  payout_id   UUID REFERENCES payout,
  bank_code   TEXT NOT NULL,
  file_date   DATE,                            -- only for a file row that belongs to no payout
  row_number  INT,
  account     TEXT NOT NULL CHECK (account IN
                ('CUSTOMER', 'HOLD', 'BANK', 'LOSS', 'RISK', 'UNEXPLAINED')),
  delta_paise BIGINT NOT NULL CHECK (delta_paise <> 0),
  created_at  TIMESTAMPTZ NOT NULL,
  UNIQUE (posting_id, account),
  FOREIGN KEY (bank_code, file_date, row_number) REFERENCES bank_file_row,
  CHECK ((payout_id IS NULL) = (row_number IS NOT NULL)),
  CHECK ((file_date IS NULL) = (row_number IS NULL))
);
CREATE INDEX ledger_entry_payout ON ledger_entry (payout_id);

CREATE TABLE timer (
  id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  payout_id UUID NOT NULL REFERENCES payout,
  kind      TEXT NOT NULL CHECK (kind IN ('RETRY', 'REFUND_DEADLINE')),
  due_at    TIMESTAMPTZ NOT NULL,
  done_at   TIMESTAMPTZ
);
CREATE INDEX timer_due ON timer (due_at) WHERE done_at IS NULL;
CREATE UNIQUE INDEX timer_open_once ON timer (payout_id, kind) WHERE done_at IS NULL;

CREATE TABLE unmatched_message (
  id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  bank_code      TEXT NOT NULL,
  bank_reference TEXT,
  source_key     TEXT NOT NULL,
  kind           TEXT NOT NULL,
  received_at    TIMESTAMPTZ NOT NULL,
  UNIQUE (bank_code, source_key)
);

CREATE TABLE review_case (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  payout_id  UUID REFERENCES payout,           -- empty when the case belongs to a file row
  bank_code  TEXT NOT NULL,
  file_date  DATE,
  row_number INT,
  reasons    TEXT[] NOT NULL CHECK (cardinality(reasons) > 0),
  opened_at  TIMESTAMPTZ NOT NULL,
  closed_at  TIMESTAMPTZ,
  FOREIGN KEY (bank_code, file_date, row_number) REFERENCES bank_file_row,
  CHECK ((payout_id IS NULL) = (row_number IS NOT NULL))
);
CREATE UNIQUE INDEX review_case_open_payout ON review_case (payout_id) WHERE closed_at IS NULL;
CREATE UNIQUE INDEX review_case_file_row ON review_case (bank_code, file_date, row_number);

CREATE TABLE case_resolution (                 -- what people did, and their idempotency keys
  case_id      BIGINT NOT NULL REFERENCES review_case,
  request_key  TEXT NOT NULL,
  request_hash BYTEA NOT NULL,
  action       TEXT NOT NULL,
  amount_paise BIGINT CHECK (amount_paise > 0),
  note         TEXT,
  resolved_by  TEXT NOT NULL,
  resolved_at  TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (case_id, request_key)
);

CREATE TABLE api_key (
  key_sha256 BYTEA PRIMARY KEY,
  owner      TEXT NOT NULL,
  role       TEXT NOT NULL CHECK (role IN ('CLIENT', 'OPERATOR'))
);

CREATE TABLE outbox (                          -- the gateway has the same table
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  topic        TEXT NOT NULL,
  message_key  TEXT NOT NULL,
  body         JSONB NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL,
  published_at TIMESTAMPTZ
);
CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;
```

### Bank profiles

| Column | Question it answers |
|---|---|
| `honours_expiry` | Does the bank reject a request that arrives after its expiry time? |
| `not_found_margin` | How long after the expiry is "not found" trustworthy? Covers clock differences and slow bank records |
| `max_wander` | How long can a request travel before the bank handles it? Includes our own longest freeze |

When and how often to ask a bank proves nothing about a payment. These are settings of the gateway, which protects the bank.

### Finding absent attempts

```sql
SELECT a.id
  FROM attempt a
 WHERE a.file_proof_at IS NULL
   AND (SELECT count(*) FROM bank_file f
         WHERE f.bank_code = a.bank_code
           AND f.file_date BETWEEN a.listed_from AND a.listed_until)
       = a.listed_until - a.listed_from + 1
   AND NOT EXISTS (SELECT 1 FROM bank_file_row r
                    WHERE r.bank_code = a.bank_code
                      AND r.bank_reference = a.bank_reference);
```

One statement sees one moment of the database. A file is therefore either completely visible to it or not at all.

## 2. nirnay-gateway

```sql
CREATE TABLE send_task (
  attempt_id        UUID PRIMARY KEY,
  bank_code         TEXT NOT NULL,
  bank_reference    TEXT NOT NULL,
  amount_paise      BIGINT NOT NULL CHECK (amount_paise > 0),
  beneficiary_token TEXT NOT NULL,
  state             TEXT NOT NULL CHECK (state IN ('READY', 'SENDING', 'ANSWERED', 'EXPIRED')),
  send_before       TIMESTAMPTZ NOT NULL,
  refund_deadline   TIMESTAMPTZ NOT NULL,
  claimed_at        TIMESTAMPTZ,
  UNIQUE (bank_code, bank_reference),
  CHECK (state IN ('READY', 'EXPIRED') OR claimed_at IS NOT NULL)
);
CREATE INDEX send_task_ready ON send_task (bank_code, send_before) WHERE state = 'READY';

CREATE TABLE check_task (
  attempt_id UUID PRIMARY KEY,                 -- can exist before its send_task: an early StopChecks
  bank_code  TEXT,
  used       INT NOT NULL DEFAULT 0 CHECK (used BETWEEN 0 AND 3),
  next_at    TIMESTAMPTZ,                      -- empty after the last check
  deadline   TIMESTAMPTZ,
  stopped_at TIMESTAMPTZ
);
CREATE INDEX check_task_due ON check_task (bank_code, used, deadline) WHERE stopped_at IS NULL;

CREATE TABLE bank_state (                      -- shared by all copies
  bank_code     TEXT PRIMARY KEY,
  failed_in_row INT NOT NULL,
  failing_since TIMESTAMPTZ,                   -- the first failure since the last success
  down_since    TIMESTAMPTZ,                   -- empty while the bank works
  next_probe_at TIMESTAMPTZ,
  back_at       TIMESTAMPTZ,                   -- when the last outage ended
  CHECK ((failed_in_row = 0) = (failing_since IS NULL)),
  CHECK ((down_since IS NULL) = (next_probe_at IS NULL))
);

CREATE TABLE call_window (
  bank_code    TEXT NOT NULL,
  kind         TEXT NOT NULL CHECK (kind IN ('SEND', 'CHECK')),
  second_start TIMESTAMPTZ NOT NULL,
  allowed      INT NOT NULL CHECK (allowed > 0),
  used         INT NOT NULL CHECK (used <= allowed),
  failed       INT NOT NULL,                   -- failures noticed in this second, perhaps of older calls
  PRIMARY KEY (bank_code, kind, second_start)
);
```

Taking one permit from the shared limit, simplified:

```sql
INSERT INTO call_window AS this (bank_code, kind, second_start, allowed, used, failed)
VALUES (:bank, :kind, date_trunc('second', clock_timestamp()), <from the last second>, 1, 0)
ON CONFLICT (bank_code, kind, second_start)
DO UPDATE SET used = this.used + 1 WHERE this.used + 1 <= this.allowed;
```

No changed row means "wait for the next second". The first permit of a second sets `allowed` for that second, from the row before: half after many failures, more after a full second, otherwise the same. The second comes from the clock of the database, so copies with different clocks agree on it. Old rows are deleted every hour.

## 3. What the database guarantees by itself

| Rule | Enforced by |
|---|---|
| A balance never goes below zero | `CHECK` on `account` |
| One payout per idempotency key | `UNIQUE (client_id, idempotency_key)` |
| All attempts of a payout use its bank | Foreign key on `(payout_id, bank_code)` |
| The same message counts once | `UNIQUE (attempt_id, source, source_key)` |
| Money is given back at most once | Unique index on `decision` |
| Only file facts have an amount | `CHECK` on `fact` |
| An entry belongs to a payout or to a file row, never both | `CHECK` on `ledger_entry` |
| One open case per payout | Unique index on `review_case` |
| Never more than three checks | `CHECK` on `check_task` |
| Never more calls in a second than allowed | `CHECK` on `call_window` |

The application's database user has no `UPDATE` or `DELETE` right on `fact`, `decision`, `ledger_entry`, `case_resolution` and `bank_profile`. Of a loaded file it can only change when it was checked, and of a row when it was applied. A separate user runs the migrations.

## 4. No single balance row

There is no row with the total of `BANK` or `HOLD`. Every payout would update it, and all payouts would queue behind it. Totals are added up from the entries. The one exception is `bank_risk`, and only payouts whose risk changes touch it, which is rare.

## 5. How long data is kept

| Data | Kept |
|---|---|
| Payouts, facts, decisions, ledger, files | For good. They are the evidence |
| Published outbox rows, done timers | 7 days |
| Check windows | 1 hour |
