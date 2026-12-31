-- Money in doubt is measured every few seconds, and only a few payouts of many are in doubt.

CREATE INDEX payout_in_doubt ON payout (bank_code, created_at) INCLUDE (amount_paise)
  WHERE status IN ('PROCESSING', 'IN_REVIEW');
