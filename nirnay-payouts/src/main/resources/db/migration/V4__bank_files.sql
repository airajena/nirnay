-- The daily files of the banks. They are loaded as a whole or not at all (ADR-008).

CREATE TABLE bank_file (
  bank_code     TEXT NOT NULL REFERENCES bank_risk,
  file_date     DATE NOT NULL,
  sha256        BYTEA NOT NULL,
  row_count     INT NOT NULL,
  debits_paise  BIGINT NOT NULL,
  credits_paise BIGINT NOT NULL,
  loaded_at     TIMESTAMPTZ NOT NULL,
  checked_at    TIMESTAMPTZ NOT NULL,          -- when we last looked whether the bank still offers the same file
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
  applied_at     TIMESTAMPTZ,                  -- set together with the fact or the entries that follow from the row
  PRIMARY KEY (bank_code, file_date, row_number),
  FOREIGN KEY (bank_code, file_date) REFERENCES bank_file
);
CREATE INDEX bank_file_row_reference ON bank_file_row (bank_code, bank_reference);
CREATE INDEX bank_file_row_to_apply ON bank_file_row (bank_code, file_date) WHERE applied_at IS NULL;

-- When a file, or the absence from all files, told us what became of the attempt.
ALTER TABLE attempt ADD COLUMN file_proof_at TIMESTAMPTZ;
CREATE INDEX attempt_without_file_proof ON attempt (listed_until) WHERE file_proof_at IS NULL;
CREATE INDEX attempt_first_file ON attempt (bank_code, listed_from);

-- A row that belongs to no payout still moved money at the bank, so it has entries of its own.
ALTER TABLE ledger_entry
  ALTER COLUMN payout_id DROP NOT NULL,
  ADD COLUMN file_date  DATE,
  ADD COLUMN row_number INT,
  DROP CONSTRAINT ledger_entry_account_check,
  ADD CONSTRAINT ledger_entry_account_check
      CHECK (account IN ('CUSTOMER', 'HOLD', 'BANK', 'LOSS', 'RISK', 'UNEXPLAINED')),
  ADD FOREIGN KEY (bank_code, file_date, row_number) REFERENCES bank_file_row,
  ADD CHECK ((payout_id IS NULL) = (row_number IS NOT NULL)),
  ADD CHECK ((file_date IS NULL) = (row_number IS NULL));
CREATE UNIQUE INDEX ledger_entry_file_row ON ledger_entry (bank_code, file_date, row_number, account, posting_id)
  WHERE row_number IS NOT NULL;

GRANT SELECT, INSERT, UPDATE (checked_at) ON bank_file TO ${app_user};
GRANT SELECT, INSERT, UPDATE (applied_at) ON bank_file_row TO ${app_user};
GRANT UPDATE (file_proof_at) ON attempt TO ${app_user};
