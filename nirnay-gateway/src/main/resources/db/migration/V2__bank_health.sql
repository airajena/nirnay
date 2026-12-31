-- What all copies of the gateway know together about each bank (docs/03 §12).

CREATE TABLE bank_state (
  bank_code     TEXT PRIMARY KEY,
  failed_in_row INT NOT NULL,
  failing_since TIMESTAMPTZ,                     -- the first failure since the last success
  down_since    TIMESTAMPTZ,                     -- empty while the bank works
  next_probe_at TIMESTAMPTZ,
  back_at       TIMESTAMPTZ,                     -- when the last outage ended
  CHECK ((failed_in_row = 0) = (failing_since IS NULL)),
  CHECK ((down_since IS NULL) = (next_probe_at IS NULL))
);

CREATE TABLE call_window (
  bank_code    TEXT NOT NULL,
  kind         TEXT NOT NULL CHECK (kind IN ('SEND', 'CHECK')),
  second_start TIMESTAMPTZ NOT NULL,
  allowed      INT NOT NULL CHECK (allowed > 0),
  used         INT NOT NULL CHECK (used <= allowed),
  failed       INT NOT NULL,                     -- failures noticed in this second, perhaps of older calls
  PRIMARY KEY (bank_code, kind, second_start)
);

GRANT SELECT, INSERT, UPDATE ON bank_state TO ${app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON call_window TO ${app_user};
