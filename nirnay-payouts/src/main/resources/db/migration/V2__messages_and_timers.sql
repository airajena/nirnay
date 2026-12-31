-- Messages to the gateway, messages nobody can place, and things to do later.

CREATE TABLE outbox (
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  topic        TEXT NOT NULL,
  message_key  TEXT NOT NULL,
  body         JSONB NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL,
  published_at TIMESTAMPTZ
);
CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;

CREATE TABLE timer (
  id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  payout_id UUID NOT NULL REFERENCES payout,
  kind      TEXT NOT NULL CHECK (kind IN ('RETRY', 'REFUND_DEADLINE')),
  due_at    TIMESTAMPTZ NOT NULL,
  done_at   TIMESTAMPTZ
);
CREATE INDEX timer_due ON timer (due_at) WHERE done_at IS NULL;
-- Planning the same thing twice is harmless.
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

GRANT SELECT, INSERT, UPDATE (published_at), DELETE ON outbox TO ${app_user};
GRANT SELECT, INSERT, UPDATE (due_at, done_at), DELETE ON timer TO ${app_user};
GRANT SELECT, INSERT ON unmatched_message TO ${app_user};
