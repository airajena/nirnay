# 10 · Bank simulator

> How the simulated banks behave and misbehave. The same rules are used twice: in one thread for `nirnay-sim` (M2), and as a real HTTP service, `nirnay-bank` (M5).

## 1. The answer key

The simulator records every rupee that really moves. This record is the truth for all checks. It is never derived from the messages the bank sends, because those can be wrong.

## 2. Life of one request

1. **Travel.** The request arrives at once, late, or never.
2. **Expiry.** If the bank honours expiry and the time has passed, it is rejected without a trace.
3. **Repeat.** If the bank still remembers the reference, it does nothing new.
4. **Decision.** Paid, declined or refused. If paid, the money moves in the answer key and the row goes into the file of that day.
5. **Answer.** Sent, or lost.
6. **Callbacks.** None, one or two, sometimes much later.
7. **Return.** A paid transfer may come back the next day.
8. **File.** After midnight, with some delay.

## 3. Default rates

All of these are invented. They are settings, and every run prints them.

| What | Rate |
|---|---|
| Request arrives within 3 s | 77% |
| Request wanders between 30 s and 6 h | 13% |
| Request is lost | 7% |
| Paid / declined / refused | 75% / 20% / 5% |
| Answer reaches us | 60% |
| Callbacks per payment | 0: 25%, 1: 50%, 2: 25% |
| Delay of a callback | up to 1 s, 1 min, 67 min or 25 h, equally likely |
| Paid transfer returned the next day | 8% |
| Status check fails | 30% |
| File is ready after midnight | 1 to 5.5 h |
| Our process crashes between claim and call, so nothing is sent | 3% |
| Our gateway gets the command too late and proves that nothing was sent | 1% |
| File is cut off, and complete two hours later | 10% |
| A message or file reaches us a second time, up to an hour later | 10% |

These rates are far worse than a real bank. Rare trouble has to be common in a test, or a test finds nothing.

## 4. Extra faults

| Fault | Used in |
|---|---|
| Says "declined" for a paid transfer, or "paid" for a declined one | E2 |
| Pays a rupee more or less | E2 |
| Down for a time, then limited capacity | E3 |
| Second file for the same day, fee without a reference | M7 |
| Hangs without closing the connection, broken body | M6 |

## 5. Control interface of `nirnay-bank`

It exists only in the simulator, has no password, and listens on localhost only.

| Call | Does |
|---|---|
| `GET /control` | Shows the business date, and how many things will still happen without anybody asking |
| `POST /control/close-day` | Ends the business day of all banks now |
| `GET /control/banks/{code}` | Shows the type, the mode and all rates of one bank |
| `PUT /control/banks/{code}/faults` | Sets the rates of §3 and §4 |
| `PUT /control/banks/{code}/mode` | `NORMAL`, `DOWN` (every call fails) or `HANGING` (every call stays silent) |
| `PUT /control/banks/{code}/capacity` | `callsPerSecond`: how many payments and checks it can handle. The rest gets an error. `0` means no limit |
| `GET /control/banks/{code}/movements` | Returns the answer key |
| `GET /control/banks/{code}/calls` | How often we paid and checked each reference, including repeats that the bank ignored |
| `POST /control/banks/{code}/files/{date}/rows` | Adds a row to a file, such as a fee. A file that was already read changes too |

**Two clocks.** Delays of hours would make tests take hours, so the setting `speed` lets the time of the banks run faster. The business date is separate and follows our calendar, because Nirnay works out from the date which files could list a payment. Closing a day by hand is safe only when no request is still on its way.

**No answer** has four forms, chosen by chance: "pending", an error, an answer that ends in the middle, and silence. The same seed and the same reference always give the same fate.

Everything lives in memory. After a restart the answer key is gone, and so are the payments.
