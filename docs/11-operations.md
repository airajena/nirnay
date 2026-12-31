# 11 · Operations

> What we watch, what wakes somebody up, and what that person does. Built in milestone M11.

## 1. Metrics

Names follow Prometheus rules. Labels are small and fixed: `bank`, `kind`, `status`. Never a payout ID, which would create a new time series per payout.

| Metric | Meaning |
|---|---|
| `nirnay_payouts_total{bank,status}` | Payouts that reached a status |
| `nirnay_in_doubt_paise{bank}` | Money whose fate is unknown |
| `nirnay_oldest_in_doubt_seconds{bank}` | Age of the oldest payout in doubt |
| `nirnay_risk_used_paise{bank}`, `nirnay_risk_limit_paise{bank}` | Our own money at stake |
| `nirnay_review_cases_open{reason}`, `nirnay_oldest_case_seconds` | Work for people |
| `nirnay_verdict_changed_total{from,to}` | A verdict that changed after it was known |
| `nirnay_bank_calls_total{bank,kind,result}` | Calls to the bank |
| `nirnay_bank_call_seconds{bank,kind}` | Their duration |
| `nirnay_bank_down{bank}` | 1 while the bank counts as down |
| `nirnay_checks_refused_total{bank}` | Checks delayed by the shared limit |
| `nirnay_file_loaded_timestamp_seconds{bank}` | When the last file was loaded |
| `nirnay_files_rejected_total{bank,reason}` | Files not loaded |
| `nirnay_unexplained_paise{bank}` | File rows nobody understands yet |
| `nirnay_outbox_oldest_seconds` | Delay between saving and publishing |

## 2. Alerts

| Alert | When | First step |
|---|---|---|
| Money in doubt grows | Oldest payout in doubt is older than 24 h | Is the bank's file missing? See `FileLate` |
| Risk limit nearly full | Above 80% for 10 min | List open cases with `MONEY_AT_RISK` for that bank. Recover or write off. Do not raise the limit first |
| `FileLate` | No file 8 h after midnight | Ask the bank. Nothing is concluded meanwhile, so waiting is safe |
| File rejected | Any | Compare the trailer with the rows. Ask for a new file. Never edit a file by hand |
| Second file for one day | Any | Compare both files before anything else |
| Bank down | For 10 min | Nothing to do for safety. Tell clients that payouts are delayed |
| Verdict left `PAID` | Any after a file had confirmed it | A return is normal. Anything else needs the explanation endpoint |
| Dead message | Any | Read the reason, fix the cause, then publish it again |
| Outbox delay | Above 60 s | Is Kafka reachable? Payouts are safe but wait |
| Case too old | Open for more than 48 h | Assign a person |
| Clocks differ | More than 5 s between service and database | Repair time synchronisation at once. Expiry depends on it |

Every alert is fired once by breaking the system on purpose (NFR-12).

## 3. Logs

JSON, one line per event, with `payoutId` and `attemptId` so that one search shows a whole history. Never in a log: beneficiary tokens, API keys, signatures, request bodies.

## 4. Dashboard

One page, top to bottom: money in doubt and risk per bank, payouts per status, bank health and calls, files, open cases, delays inside our services.
