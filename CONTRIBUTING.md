# Contributing

Thank you for looking. Bug reports and questions are welcome as issues.

## Before you change something

- Read the [design](docs/03-design.md). For anything larger than a fix, open an issue first.
- If you change behaviour, change the document in the same commit.
- If you change a decision, add a [decision record](docs/adr/README.md).

## Commits

[Conventional Commits](https://www.conventionalcommits.org), in the imperative mood:

```
feat(core): post the difference between target and current books
```

| Type | For |
|---|---|
| `feat` | New behaviour |
| `fix` | A corrected mistake |
| `test` | Tests only |
| `perf` | Faster, same behaviour |
| `refactor` | Better structure, same behaviour |
| `docs` | Documents only |
| `build`, `ci` | Build and automation |

Scopes: `core`, `sim`, `messaging`, `payouts`, `gateway`, `bank`, `adr`, `deploy`. One commit does one thing, and the build is green after each. The body says why, if the title does not.

## Code

- Names come from the [glossary](docs/glossary.md).
- A comment says why, not what.
- Refer to requirement IDs, such as `G1` or `FR-14`, where a rule is not obvious.
- Money is `Money`, never a plain `long`.
- `nirnay-core` never reads a clock. Time is a parameter.

## Tests

- A bug fix starts with a test that fails.
- A test name says what must be true: `lateSuccessAfterRefundBecomesRisk`.
- No fixed sleeps. Wait for a condition.
- Tests of the services start PostgreSQL and Kafka in Docker. Without enough memory for that, point `NIRNAY_TEST_POSTGRES` and `NIRNAY_TEST_KAFKA` at throwaway servers of your own. Tests that freeze a server are skipped then.
