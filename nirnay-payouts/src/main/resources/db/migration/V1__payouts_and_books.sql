-- Payouts, what we know about them, what we decided, and the books. Explained in docs/06-data-model.md.
-- Money is always whole paise. Positive ledger entries are debits, negative ones credits.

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
  checks_after         INTERVAL[] NOT NULL CHECK (cardinality(checks_after) BETWEEN 0 AND 3),
  checks_per_second    INT NOT NULL CHECK (checks_per_second > 0),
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
  created_at      TIMESTAMPTZ NOT NULL,
  UNIQUE (payout_id, number),
  UNIQUE (bank_code, bank_reference),
  FOREIGN KEY (payout_id, bank_code) REFERENCES payout (id, bank_code),
  FOREIGN KEY (bank_code, profile_version) REFERENCES bank_profile
);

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

CREATE TABLE ledger_entry (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  posting_id  UUID NOT NULL,
  payout_id   UUID NOT NULL REFERENCES payout,
  bank_code   TEXT NOT NULL,
  account     TEXT NOT NULL CHECK (account IN ('CUSTOMER', 'HOLD', 'BANK', 'LOSS', 'RISK')),
  delta_paise BIGINT NOT NULL CHECK (delta_paise <> 0),
  created_at  TIMESTAMPTZ NOT NULL,
  UNIQUE (posting_id, account)
);
CREATE INDEX ledger_entry_payout ON ledger_entry (payout_id);

CREATE TABLE api_key (
  key_sha256 BYTEA PRIMARY KEY,
  owner      TEXT NOT NULL,
  role       TEXT NOT NULL CHECK (role IN ('CLIENT', 'OPERATOR'))
);

-- The application can add facts, decisions and entries, but never change or delete them.
GRANT SELECT, INSERT ON fact, decision, ledger_entry TO ${app_user};
GRANT SELECT, INSERT, UPDATE (status, provisional) ON payout TO ${app_user};
GRANT SELECT, INSERT ON attempt TO ${app_user};
GRANT SELECT, UPDATE (available_paise) ON account TO ${app_user};
GRANT SELECT, UPDATE (used_paise) ON bank_risk TO ${app_user};
GRANT SELECT ON bank_profile, api_key TO ${app_user};
