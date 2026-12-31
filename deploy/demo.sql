-- Four simulated banks, one customer and two API keys, so that there is something to try. Safe to run again.

INSERT INTO bank_risk (bank_code, limit_paise)
VALUES ('BANK_A', 100000000), ('BANK_B', 100000000), ('BANK_C', 100000000), ('BANK_D', 100000000)
ON CONFLICT DO NOTHING;

-- Only the bank of type C rejects expired requests (docs/09 §3).
INSERT INTO bank_profile
VALUES ('BANK_A', 1, FALSE, '1 min', '1 min', '6 h'),
       ('BANK_B', 1, FALSE, '1 min', '1 min', '6 h'),
       ('BANK_C', 1, TRUE, '1 min', '1 min', '6 h'),
       ('BANK_D', 1, FALSE, '1 min', '1 min', '6 h')
ON CONFLICT DO NOTHING;

INSERT INTO account (id, client_id, available_paise)
VALUES ('00000000-0000-0000-0000-000000000001', 'demo-shop', 1000000000)
ON CONFLICT DO NOTHING;

INSERT INTO api_key (key_sha256, owner, role)
VALUES (sha256(convert_to(:'client_key', 'UTF8')), 'demo-shop', 'CLIENT'),
       (sha256(convert_to(:'operator_key', 'UTF8')), 'demo-operator', 'OPERATOR')
ON CONFLICT DO NOTHING;
