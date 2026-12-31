# 11 · Operations

> What we watch, what wakes somebody up, and what that person does.

```bash
./gradlew start
docker compose --profile monitoring up -d    # Grafana on http://127.0.0.1:3000, Prometheus on http://127.0.0.1:9090
```

## 1. Metrics

Each service offers them under `/actuator/prometheus` on a port of its own, 9080 for payouts and 9081 for the gateway. Clients must not reach these ports. Labels are few and fixed. Never a payout ID, which would create a new time series per payout, and never a name that a caller can invent.

**Read from the database** every 15 seconds. All copies report the same value, so queries use `max` and never `sum`:

| Metric | Meaning |
|---|---|
| `nirnay_in_doubt_paise{bank}` | Money of payouts without an outcome |
| `nirnay_oldest_in_doubt_seconds{bank}` | Age of the oldest one |
| `nirnay_risk_used_paise{bank}`, `nirnay_risk_limit_paise{bank}` | Our own money at stake |
| `nirnay_review_cases_open{reason}`, `nirnay_oldest_case_seconds` | Work for people |
| `nirnay_file_late_seconds{bank}` | Time since the end of the oldest day without a file |
| `nirnay_unexplained_paise{bank}` | File rows that belong to no payout |
| `nirnay_bank_down{bank}` | 1 while the bank counts as down |
| `nirnay_checks_waiting{bank}` | Status checks that are due but have no permit |
| `nirnay_outbox_oldest_seconds` | How long the oldest message waits for Kafka |
| `nirnay_clock_difference_seconds` | Between this service and the database |
| `nirnay_measured_timestamp_seconds` | When these values were read. If it is old, all of them are |

**Counted by each copy.** Queries use `sum` over `rate` or `increase`:

| Metric | Meaning |
|---|---|
| `nirnay_payouts_total{bank,status}` | Payouts that reached a status |
| `nirnay_bank_call_seconds{bank,kind,result}` | Calls to the bank. `result` is `answer`, `silence` or `no-connection` |
| `nirnay_files_rejected_total{bank,reason}` | `broken` or `different` |
| `nirnay_callbacks_forged_total{bank}` | Callbacks with a wrong signature |
| `nirnay_dead_messages_total{topic}` | Messages that nobody can use |
| `http_server_requests_seconds` | Requests to our API |

Counters start at zero as soon as their labels are known. Otherwise Prometheus sees the first event as a counter that was always 1.

## 2. Alerts and what to do

The rules are in [alerts.yaml](../deploy/monitoring/alerts.yaml).

| Alert | When | What to do |
|---|---|---|
| `MoneyInDoubtTooLong` | A payout has no outcome after 24 h | Is a file missing? See `FileLate`. Otherwise look at the explanation of the payout |
| `RiskLimitNearlyFull` | Above 80% for 10 min | List the open cases with `MONEY_AT_RISK` of that bank. Recover or write off. Do not raise the limit first |
| `CaseTooOld` | Open for more than 48 h | Assign a person |
| `UnexplainedMoney` | A row belongs to no payout for 1 h | Ask the bank what it is. A fee is closed with `EXPLAIN_ROW` |
| `BankDown` | For 10 min | Nothing to do for safety. Tell clients that payouts are delayed |
| `FileLate` | No file 8 h after midnight | Ask the bank. Nothing is concluded meanwhile, so waiting is safe |
| `FileBroken` | For 30 min | Compare the last line with the rows. Ask for a new file. Never edit a file by hand |
| `SecondFileForOneDay` | At once | Compare both files. The first one stays in use until a person decides |
| `ForgedCallbacks` | More than 10 in 15 min | Did the bank change its secret? If not, block the sender. Nothing was stored |
| `ServiceDown` | A copy does not answer for 2 min | Read its log. The other copy goes on, and nothing is lost |
| `OutboxDelay` | A message waits for more than 1 min | Is Kafka reachable? Payouts are safe but wait |
| `DeadMessage` | At once | The log of the service has the reason. Fix the cause, then publish the message again from the `.dead` topic. Repeats do no harm |
| `DatabaseUnreachable` | No values for 2 min | Clients get `503`, and nothing is accepted that could be lost. Repair the database |
| `ClocksDiffer` | More than 5 s | Repair the time synchronisation at once. Expiry depends on it |

**Changing the risk limit:** `UPDATE bank_risk SET limit_paise = … WHERE bank_code = …` as the owner of the database. Lowering it stops new refunds in doubt and undoes none.

**A bank changes its behaviour:** insert a new version into `bank_profile`. Attempts keep the version they were made with.

## 3. Logs

In Docker, one JSON object per line. The history of a payout is not in the log but in its explanation, which is complete and never deleted ([04 §2](04-api.md#explanation)).

Never in a log: beneficiary tokens, API keys, secrets, signatures, request bodies. The system test reads all logs after each run and looks for them (NFR-10).

## 4. Dashboard

One page, top to bottom: money in doubt and at risk, payouts and requests, banks, our own services. It is a [file](../deploy/monitoring/dashboards/nirnay.json) in this repository, so changes go through a review.

## 5. Game day

An alert that never fired may be broken. The [game day](../nirnay-system/src/test/java/io/github/airajena/nirnay/system/GameDayTest.java) starts the real services and a real Prometheus with the real rules, breaks one thing after the other, and waits for each alert. Hours become tenths of a second, by replacing the numbers in the rules.

| We break | Alerts that must fire |
|---|---|
| One bank refuses every call, and its last file never comes | `BankDown`, `MoneyInDoubtTooLong`, `FileLate` |
| One bank stays silent, with room for one refund in doubt | `RiskLimitNearlyFull`, `CaseTooOld` |
| One file is cut off, one has an unknown row and is replaced later | `FileBroken`, `UnexplainedMoney`, `SecondFileForOneDay` |
| 40 callbacks with a wrong signature | `ForgedCallbacks` |
| Garbage in a Kafka topic | `DeadMessage` |
| A message that Kafka refuses | `OutboxDelay` |
| The connection to the database freezes | `DatabaseUnreachable` |
| A copy is killed | `ServiceDown` |

Before that, no alert may fire. A new alert without a part here fails the test. Only `ClocksDiffer` is not fired, because nobody can set the clock of a test machine wrong. A test gives the service a wrong clock instead.

**What it found:** files were fetched one bank after the other. A bank that hung delayed the files of all others, by up to five minutes per missing day. Now each bank has its own round.
