# Transaction Repair System

When the `getCode` API fails, this service **parks** the transaction in a database instead of losing it.
A support team can then see **why** it failed and **release** it so it is re-processed and sent downstream.

- **Technical failures** (API down, timeout) are retried automatically with exponential backoff.
- **Missing data** (customer has no code yet) waits for a person: create the code, then release.
- Every release is **audited** with the operator's id and comment. Transactions are **never processed twice**.

Design write-up: **[DESIGN.md](DESIGN.md)** covers the architecture, sync vs. async choice, DB schema,
error handling, idempotency and audit.

## Tech stack

Java 17 · Spring Boot 3.2 (Web, Data JPA, Validation) · H2 (file-based) · vanilla HTML/JS console · JUnit 5

## Run it

```bash
mvn spring-boot:run
```

Open **http://localhost:8080**. Everything runs in one process: the getCode API and the downstream system
are simulated by mock endpoints in the same app, called over real HTTP.

Other URLs: H2 console at `http://localhost:8080/h2-console` (JDBC URL `jdbc:h2:file:./data/repairdb`, user `sa`, no password).

### Run against Oracle (12c or later)

The `oracle` profile switches the datasource to Oracle and creates the tables from
[`schema-oracle.sql`](src/main/resources/schema-oracle.sql) on startup. It is safe to re-run, because existing objects are skipped.
Credentials come from environment variables:

```bash
export ORACLE_URL='jdbc:oracle:thin:@//dbhost:1521/ORCLPDB1'
export ORACLE_USER=REPAIR
export ORACLE_PASSWORD='...'
mvn spring-boot:run -Dspring-boot.run.profiles=oracle
# or: java -jar target/transaction-repair-system-1.0.0.jar --spring.profiles.active=oracle
```

The schema user needs `CREATE SESSION` and `CREATE TABLE`, plus quota on its tablespace.
H2 stays the default so the app and the tests run without a database server.

Run the tests:

```bash
mvn test
```

## Demo script (about 3 minutes)

1. Enter your user id in the top-right box (for example `alice`).
2. **Happy path:** submit for `CUST-1001`. It goes to **Delivered** within a second.
3. **Missing data:** submit for `CUST-9001`. It appears in the repair queue as `DATA_MISSING / CODE_NOT_FOUND`
   with the hint *"Create the code ... then release"*. No automatic retry is scheduled.
   - Click **Release** now: it fails again and goes back to the queue with attempts = 2.
   - Under *External systems*, create a code for `CUST-9001`, add a comment (for example `SUP-42`), click **Release**: it is delivered.
4. **Technical failure:** tick *getCode API outage*, submit for `CUST-1002`. It is parked as `TECHNICAL` with a
   *next retry* time. Untick the outage; the scheduler delivers it at the next retry (30 s), or release it immediately.
   Tick *getCode API slow* to see `CODE_API_TIMEOUT` instead.
5. **Downstream failure:** tick *Downstream outage* and submit. It is parked as `DOWNSTREAM`, and the code is kept, so a retry does not call getCode again.
6. Click any transaction to see its **audit trail**: who did what, when, and the status change.

## API

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/transactions` | Mobile intake. `202` new / `200` repeat of the same `clientReference` |
| `GET` | `/api/transactions[?status=PARKED]` | List transactions |
| `GET` | `/api/transactions/{id}` | One transaction |
| `GET` | `/api/transactions/{id}/audit` | Audit trail |
| `GET` | `/api/repairs[?view=active\|open\|all&category=DATA_MISSING&customerId=]` | Repair queue |
| `GET` | `/api/repairs/summary` | Open cases per failure category |
| `GET` | `/api/repairs/{transactionId}` | One repair case |
| `POST` | `/api/repairs/{transactionId}/release` | Release one. Header `X-User` required. Body `{"comment": "..."}` |
| `POST` | `/api/repairs/release` | Bulk release. Header `X-User`. Body `{"transactionIds": [...], "comment": "..."}` |
| `POST` | `/api/simulation/code-service` | `{"outage": true}` or `{"latencyMs": 5000}` |
| `POST` | `/api/simulation/downstream` | `{"outage": true}` |
| `POST` | `/api/simulation/codes` | `{"customerId": "CUST-9001"}`, the manual step in the Code Admin app |

Errors are RFC 7807 `application/problem+json`: `400` validation, `404` unknown id, `409` not releasable.

```bash
# Transaction for a customer without a code -> parked
curl -s -X POST localhost:8080/api/transactions -H 'Content-Type: application/json' \
  -d '{"clientReference":"APP-123","customerId":"CUST-9001","amount":500,"currency":"INR"}'

curl -s 'localhost:8080/api/repairs?category=DATA_MISSING'

# Fix the data, then release
curl -s -X POST localhost:8080/api/simulation/codes -H 'Content-Type: application/json' -d '{"customerId":"CUST-9001"}'
curl -s -X POST localhost:8080/api/repairs/<transactionId>/release \
  -H 'Content-Type: application/json' -H 'X-User: alice' -d '{"comment":"Code created, ticket SUP-42"}'

curl -s localhost:8080/api/transactions/<transactionId>/audit
```

## Configuration (`application.yml`)

| Property | Default | Meaning |
|---|---|---|
| `app.retry.max-auto-retries` | `3` | Automatic retries for TECHNICAL / DOWNSTREAM failures |
| `app.retry.initial-backoff` | `30s` | First retry delay; doubles each time (`backoff-multiplier`) |
| `app.retry.stuck-processing-threshold` | `2m` | When a `PROCESSING` transaction is treated as a crashed worker |
| `app.integration.read-timeout-ms` | `2000` | getCode / downstream read timeout |
| `app.integration.code-service-base-url` | blank | Real getCode URL; blank means use the built-in mock |

## Project layout

```
src/main/java/com/repair
├── domain/        Transaction, ParkedTransaction, AuditEvent, enums (state machine lives here)
├── repository/    Spring Data repositories, incl. the atomic status compare-and-set
├── service/       Intake, TransactionProcessor, RepairService (release / retry), RetryScheduler, AuditService
├── integration/   getCode + downstream HTTP clients, failure classification
├── mock/          Simulated getCode API, Code Admin app and downstream system
└── web/           REST controllers, DTOs, RFC 7807 error handling
src/main/resources
├── schema.sql     Database schema (source of truth)
└── static/        Support console (index.html)
src/test/java      End-to-end lifecycle tests over real HTTP
```

## Tests

`TransactionRepairLifecycleTest` runs the whole app on a random port and covers:

- happy path delivered without parking
- missing code → parked → code created → released by an operator → delivered, with the operator in the audit trail; a second release gets `409`
- API outage → parked as TECHNICAL → automatic retry delivers it once the API recovers
- timeout classified as TECHNICAL; automatic retries stop at the limit
- downstream failure keeps the code; the retry does not call getCode again
- the same `clientReference` twice creates one transaction and one downstream delivery
- **5 concurrent releases → exactly one `202`, four `409`, one downstream delivery**
- release without an operator id → `400`; invalid intake → `400`
