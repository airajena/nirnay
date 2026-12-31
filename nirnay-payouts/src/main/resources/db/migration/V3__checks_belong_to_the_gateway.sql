-- How often to ask a bank is no rule about proof. The gateway protects the bank, so it owns these settings.

ALTER TABLE bank_profile
  DROP COLUMN checks_after,
  DROP COLUMN checks_per_second;
