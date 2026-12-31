-- What to send, what to ask, and what to tell the payouts service.

CREATE TABLE send_task (
  attempt_id        UUID PRIMARY KEY,            -- a repeated command changes nothing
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
  attempt_id UUID PRIMARY KEY,                   -- can exist before its send_task: an early StopChecks
  bank_code  TEXT,
  used       INT NOT NULL DEFAULT 0 CHECK (used BETWEEN 0 AND 3),
  next_at    TIMESTAMPTZ,                        -- empty after the last check
  deadline   TIMESTAMPTZ,
  stopped_at TIMESTAMPTZ
);
CREATE INDEX check_task_due ON check_task (bank_code, used, deadline) WHERE stopped_at IS NULL;

CREATE TABLE outbox (
  id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  topic        TEXT NOT NULL,
  message_key  TEXT NOT NULL,
  body         JSONB NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL,
  published_at TIMESTAMPTZ
);
CREATE INDEX outbox_unpublished ON outbox (id) WHERE published_at IS NULL;

-- What was sent, to whom and how much cannot be changed afterwards.
GRANT SELECT, INSERT, UPDATE (state, claimed_at) ON send_task TO ${app_user};
GRANT SELECT, INSERT, UPDATE (used, next_at, stopped_at) ON check_task TO ${app_user};
GRANT SELECT, INSERT, UPDATE (published_at), DELETE ON outbox TO ${app_user};
