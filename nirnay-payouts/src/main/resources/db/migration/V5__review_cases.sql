-- What needs a person, and what people did about it.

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
  CHECK ((payout_id IS NULL) = (row_number IS NOT NULL)),
  CHECK ((file_date IS NULL) = (row_number IS NULL))
);
CREATE UNIQUE INDEX review_case_open_payout ON review_case (payout_id) WHERE closed_at IS NULL;
CREATE UNIQUE INDEX review_case_file_row ON review_case (bank_code, file_date, row_number);
CREATE INDEX review_case_open ON review_case (id) WHERE closed_at IS NULL;

CREATE TABLE case_resolution (
  case_id      BIGINT NOT NULL REFERENCES review_case,
  request_key  TEXT NOT NULL,                  -- the Idempotency-Key
  request_hash BYTEA NOT NULL,
  action       TEXT NOT NULL,
  amount_paise BIGINT CHECK (amount_paise > 0),
  note         TEXT,
  resolved_by  TEXT NOT NULL,
  resolved_at  TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (case_id, request_key)
);

GRANT SELECT, INSERT, UPDATE (reasons, closed_at) ON review_case TO ${app_user};
GRANT SELECT, INSERT ON case_resolution TO ${app_user};
