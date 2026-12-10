# Transaction Repair System: Technical Design

## 1. Problem

A mobile transaction needs a customer **code** from the `getCode` API before it can be sent to the
downstream system. `getCode` fails in two different ways:

| Failure | Example | Can a retry fix it? |
|---|---|---|
| **Technical** | API down, HTTP 5xx, timeout | Yes, once the API recovers |
| **Missing data** | Customer has no code yet (HTTP 404) | No, only after someone creates the code in another application |

Today either failure loses the transaction. The goal is to **park** failed transactions in a database,
let a support team **see why** they failed, and **release** them for re-processing once the cause is fixed.

## 2. Architecture overview

```mermaid
flowchart LR
    App[Mobile app] -->|POST /api/transactions| Intake
    subgraph TRS[Transaction Repair System - Spring Boot]
        Intake[Intake API] -->|1. persist RECEIVED| DB[(H2 / RDBMS)]
        Intake -->|2. after commit| Pool[Async worker pool]
        Pool --> Proc[TransactionProcessor]
        Proc -->|3. getCode| CodeAPI
        Proc -->|4. send + Idempotency-Key| Down
        Proc -->|success: SENT / failure: PARKED| DB
        Sched[Retry scheduler] -->|due TECHNICAL / DOWNSTREAM| Pool
        Sched -->|stuck PROCESSING| DB
        Repair[Repair API + console] -->|release: PARKED to PROCESSING| DB
        Repair -->|after commit| Pool
    end
    CodeAPI[getCode API]
    Down[Downstream system]
    Support[Support team] -->|view, filter, release| Repair
    Admin[Code Admin app] -.manual code creation.-> CodeAPI
```

| Component | Responsibility |
|---|---|
| **Intake API** | Validates the request and stores it as `RECEIVED` **before** any external call, so nothing is lost. Idempotent on the app's `clientReference`. Returns `202 Accepted`. |
| **TransactionProcessor** | Calls `getCode`, then the downstream system. **Classifies** every failure (`TECHNICAL` / `DATA_MISSING` / `DOWNSTREAM`) and parks the transaction. External calls run outside DB transactions. |
| **Parking lot** (`parked_transactions`) | One repair case per failed transaction: reason, attempts, next retry, last release. |
| **Retry scheduler** | Retries transient failures with exponential backoff (default 3 retries: 30 s, 60 s, 120 s). Never auto-retries `DATA_MISSING`. Also recovers transactions whose worker crashed. |
| **Repair API + console** | Lists parked transactions with the reason and the action to take. Single and bulk release, each audited with the operator's id. |
| **Audit log** (`audit_events`) | Append-only history of every state change, written in the same DB transaction as the change. |

### Transaction lifecycle

```mermaid
stateDiagram-v2
    [*] --> RECEIVED: mobile request stored
    RECEIVED --> PROCESSING: worker claims it
    PROCESSING --> SENT: downstream acknowledged
    PROCESSING --> PARKED: getCode / downstream failed
    PARKED --> PROCESSING: auto-retry (transient only)
    PARKED --> PROCESSING: manual release (operator)
    SENT --> [*]
```

Every arrow out of `RECEIVED` or `PARKED` is a single atomic compare-and-set:
`UPDATE transactions SET status='PROCESSING' WHERE id=? AND status='PARKED'`.
Whoever gets "1 row updated" owns the transaction; everyone else gets `409 Conflict`.

## 3. Implementation strategy: asynchronous (with a synchronous write)

**Choice:** the request is **persisted synchronously** and **processed asynchronously**.

1. `POST /api/transactions` writes the row and returns `202 Accepted` with the transaction id (milliseconds).
2. After the DB commit, the id goes to a worker pool that calls `getCode` and the downstream system.
3. Releases and retries use the same path: claim the row, then hand off to the worker after commit.

**Why asynchronous**

- **No lost transactions.** The data is safe in the DB before the first external call. In a synchronous
  design a crash or timeout in the middle of the request is exactly how transactions get lost today.
- **The failure modes are slow or long-lived.** A timeout holds a request thread for seconds, and a
  missing code can take hours or days to fix. Neither belongs inside the mobile app's HTTP request.
- **One code path for first attempts, retries and releases**, so a release behaves exactly like the original attempt.
- **Fast release for operators.** A release returns immediately even if `getCode` is slow; the console shows the outcome.
- **Backpressure.** The bounded worker pool and the scheduler control how hard a recovering API is hit.

**Trade-off:** the app does not get the final result in the response. It gets a transaction id and can
poll `GET /api/transactions/{id}` (in production: a push notification or webhook).

**Production path:** the in-process `@Async` hand-off and `@Scheduled` poller would become a message
broker (Kafka / RabbitMQ / SQS) with a dead-letter queue, using a transactional outbox so the DB write
and the message publish stay atomic. The state machine, tables and APIs stay the same.

## 4. Data design

Source of truth: [`src/main/resources/schema.sql`](src/main/resources/schema.sql).

```mermaid
erDiagram
    transactions ||--o| parked_transactions : "has repair case"
    transactions ||--o{ audit_events : "history"
    transactions {
        varchar id PK
        varchar client_reference UK "idempotency key from app"
        varchar customer_id
        decimal amount
        varchar currency
        varchar status "RECEIVED|PROCESSING|PARKED|SENT"
        varchar customer_code "set once getCode succeeds"
        varchar downstream_ref
        timestamp created_at
        timestamp updated_at
        timestamp sent_at
        bigint version "optimistic lock"
    }
    parked_transactions {
        varchar id PK
        varchar transaction_id FK,UK
        varchar state "OPEN|RETRYING|RELEASED|RESOLVED"
        varchar failure_category "TECHNICAL|DATA_MISSING|DOWNSTREAM"
        varchar failure_code "CODE_NOT_FOUND, CODE_API_TIMEOUT, ..."
        varchar failure_message
        int attempt_count
        int auto_retry_count
        timestamp next_retry_at "NULL = wait for operator"
        timestamp first_parked_at
        timestamp last_failed_at
        int release_count
        varchar released_by
        timestamp released_at
        varchar release_comment
        timestamp resolved_at
        bigint version
    }
    audit_events {
        bigint id PK
        varchar transaction_id FK
        varchar event_type "RECEIVED|PARKED|AUTO_RETRY|MANUAL_RELEASE|SENT|..."
        varchar actor "system or operator id"
        varchar from_status
        varchar to_status
        varchar details
        timestamp occurred_at
    }
```

Design notes:

- **Separate parking table** instead of extra columns on `transactions`: the support queue becomes a small,
  indexed table (`state, failure_category` and `state, next_retry_at`) and the core table stays lean.
- **One repair case per transaction** (unique `transaction_id`), reused if the transaction fails again after a
  release. The support team sees one current row; the full history is in `audit_events`.
- **`failure_category` drives behaviour** (auto-retry or not, which hint to show). **`failure_code` is for people**
  (`CODE_NOT_FOUND`, `CODE_API_TIMEOUT`, `CODE_API_UNAVAILABLE`, `DOWNSTREAM_UNAVAILABLE`, `STUCK_PROCESSING`).
- **`customer_code` is stored** as soon as `getCode` succeeds. If only the downstream call fails, a retry does
  not call `getCode` again.
- **Databases:** H2 (file-based, the default) keeps parked transactions across restarts with no setup. The `oracle`
  profile runs the same model on Oracle 12c+ ([`schema-oracle.sql`](src/main/resources/schema-oracle.sql):
  `VARCHAR2`/`NUMBER`, an `IDENTITY` audit id, and `CHECK` constraints on the status columns).

## 5. Error handling

| Situation | Detected as | Category / code | What happens |
|---|---|---|---|
| `getCode` returns 404 or an empty code | HTTP status | `DATA_MISSING` / `CODE_NOT_FOUND` | Parked; **no auto-retry**; console says "create the code, then release" |
| `getCode` 5xx / 429 | HTTP status | `TECHNICAL` / `CODE_API_UNAVAILABLE` | Parked; auto-retry with backoff |
| `getCode` timeout / connection refused | `ResourceAccessException` (2 s read timeout) | `TECHNICAL` / `CODE_API_TIMEOUT` | Parked; auto-retry with backoff |
| Downstream unavailable | any client error | `DOWNSTREAM` / `DOWNSTREAM_UNAVAILABLE` | Parked with the code kept; auto-retry |
| Auto-retries exhausted | `auto_retry_count >= max` | unchanged | `next_retry_at = NULL`; console says "retries exhausted, check the system, then release" |
| Release, but the cause is not fixed | fails again | same | Parked again; `attempt_count` goes up; both attempts in the audit trail |
| Worker crashes mid-flight | `PROCESSING` older than threshold | `TECHNICAL` / `STUCK_PROCESSING` | Parked by the scheduler, then retried (safe: see idempotency) |
| Crash between commit and hand-off | `RECEIVED` older than threshold | n/a | Re-dispatched by the scheduler |
| Unexpected exception | catch-all | `TECHNICAL` / `UNEXPECTED_ERROR` | Parked, never dropped |
| Bad input from the app | Bean Validation | n/a | `400` with field messages (RFC 7807) |
| Release of a non-parked transaction | compare-and-set returns 0 | n/a | `409 Conflict` |
| Release without an operator id | missing `X-User` | n/a | `400` |

## 6. Impact and risk analysis

### Idempotency: no transaction is processed twice

Protection is layered, so no single mistake causes a double payment:

1. **Idempotent intake.** `client_reference` (generated by the app per user action) is `UNIQUE`. A retried
   request returns the original transaction (`200`) instead of creating a second one. A concurrent
   duplicate is stopped by the constraint.
2. **Single owner per attempt.** `RECEIVED/PARKED → PROCESSING` is an atomic conditional `UPDATE`. Two
   operators clicking Release, or an operator and the scheduler racing, cannot both win. The losers get
   `409`. The test `concurrentReleases_onlyOneWins_andDownstreamReceivesItOnce` fires 5 parallel releases.
3. **Terminal state.** `SENT` can never be claimed again, and a resolved case cannot be released.
4. **Idempotent downstream call.** The transaction id is sent as the `Idempotency-Key` header. If we crash
   after the downstream system accepted but before we stored `SENT`, the resend returns the original
   reference instead of creating a second posting. This makes crash recovery (`STUCK_PROCESSING`) safe.
5. **Optimistic locking** (`version` columns) rejects lost updates from concurrent edits with `409`.

Residual risk: layer 4 depends on the downstream system honouring the idempotency key. If it cannot,
the fallback is a reconciliation query to the downstream system before re-sending a `STUCK_PROCESSING` transaction.

### Auditability: who released what, and why

- **Every** state change writes an `audit_events` row **in the same DB transaction** as the change.
  A release cannot commit without its audit record.
- A release **requires an operator identity** (`X-User`; in production taken from the SSO/JWT principal,
  not a header) and accepts a free-text comment such as a ticket number. Both go into the audit row.
  `parked_transactions` also keeps `released_by / released_at / release_comment` for the queue view.
- The table is **append-only** (no update/delete paths in code; columns are `updatable = false`). In
  production, also revoke `UPDATE/DELETE` on the table from the application's DB user.
- `GET /api/transactions/{id}/audit` returns the complete timeline. For example:
  `RECEIVED → PROCESSING_STARTED → PARKED (DATA_MISSING) → MANUAL_RELEASE by alice "Code created per SUP-42" → CODE_RETRIEVED → SENT`.

### Other risks

| Risk | Mitigation |
|---|---|
| Retry storm against a recovering `getCode` API | Exponential backoff, retry cap, bounded worker pool |
| Data-missing cases pile up silently | Dashboard counters per category; production: alert on age of oldest `OPEN` case |
| Operator releases before the code exists | Harmless: it parks again with `attempt_count + 1`, visible in the audit trail |
| Sensitive data in logs or failure messages | Only ids and codes are logged; no amounts or PII in messages |
| Single-instance scheduler | For multiple instances, the compare-and-set already prevents double work; add ShedLock or a broker for efficiency |
