# wallet-ledger-api — Plan

A Java 21 + Spring Boot wallet/ledger REST API. Demonstrates patterns used in banking/fintech
backends: JWT-authenticated users, IDR wallets, top-ups and transfers posted to a double-entry
ledger, idempotent money endpoints, safe concurrent transfers, and cursor-paginated history.

No live hosting: `docker compose up --build` runs everything locally.

---

## 1. Working rules

1. **Small numbered steps.** One step at a time (Section 7). Each step ends with `./mvnw verify`
   green plus manual verify commands, then work stops for review.
2. **The author does all git work.** Tooling never runs `git add/commit/push` and never adds
   `Co-Authored-By` lines.
3. **Secrets never in the repo.**
   - The RS256 private key, admin password and both DB passwords (owner for migrations,
     least-privilege role for the app) come from environment variables.
   - For local dev only, a missing JWT key pair is generated in memory at startup (and a warning is
     logged). Startup fails if the admin password is not set.
   - `.env` is git-ignored; only `.env.example` with **blank values** is committed.
   - CI has a secret-scan job (`scripts/check-no-private-keys.sh`) that **fails if any file
     contains a PEM private-key header**: `BEGIN PRIVATE KEY` between five-dash markers, with
     or without a key type such as RSA, EC or OPENSSH.
4. **Verify exact versions before pinning.** Before pinning any dependency, Maven plugin, GitHub
   Action or Docker image, confirm that **exact tag/version exists** — not just the major:
   - Maven artifacts: `repo1.maven.org/.../maven-metadata.xml`
   - GitHub Actions: `git ls-remote --tags https://github.com/<owner>/<action>`; pin by full
     version tag (or commit SHA with a version comment)
   - Docker images: registry API, e.g. `hub.docker.com/v2/repositories/library/<image>/tags/<tag>`
5. **One Postgres image tag everywhere.** docker compose, Testcontainers and CI all use the same
   tag. It is written once, in `compose.yaml`. Testcontainers reads it from there
   (`support/PostgresImage`). Tests check that the tag is an exact version, not just a major, and
   that the running server version matches it.

## 2. Pinned versions (verified 2026-12-01)

| Component | Version | Notes |
|---|---|---|
| Java | 21 | Local JDK 21.0.13 |
| Spring Boot | **4.2.0** (released 2026-11-19) | 4.2 open-source support until **2027-12-31**. Fallback **4.1.3** (supported to 2027-07-31) only if springdoc does not work with 4.2.0 — decision recorded in the README. 3.5.x was rejected: its open-source support ended 2026-06-30. 4.0.x was rejected: support ends 2026-12-31. |
| Build tool | **Maven 3.10.2** via `mvnw` | Maven 4 is still a release candidate (rc-7) |
| springdoc-openapi | **3.2.1** | Built against Boot 4.2.0 (the parent in its POM); confirmed working in Step 1 |
| Maven Wrapper | 3.3.4 (`only-script`) | Pins Maven 3.10.2 with `distributionSha256Sum` (checked against the official `.sha512`) |
| Spotless Maven plugin | 3.12.0 | google-java-format 2.0.0; `spotless:check` is bound to `verify` |
| PostgreSQL | **`postgres:18.7-alpine`** | Tag verified on Docker Hub. 19.0 was skipped because it is too new (released 2026-11-16) |
| JDK build image | `eclipse-temurin:21.0.13_9-jdk-noble` | Exact tag verified on Docker Hub (instead of the moving `21-jdk` tag) |
| JRE runtime image | `eclipse-temurin:21.0.13_9-jre-noble` | Exact tag verified on Docker Hub (instead of the moving `21-jre` tag) |
| Kafka client | **`org.apache.kafka:kafka-clients` 4.4.0** | Managed by Spring Boot 4.2.0 (`kafka.version`), not pinned in the POM; on Maven Central, and its newest release (verified 2026-12-02) |
| Kafka (tests) | **`apache/kafka:4.4.0`** | Same exact tag as wallet-risk-service's `compose.yaml`; on Docker Hub, amd64 and arm64, pushed 2026-10-22 (verified 2026-12-02). Written once, in `support/KafkaBroker`; this repo's compose has no Kafka |
| Testcontainers Kafka | **`testcontainers-kafka` 2.0.5** | Managed by Spring Boot 4.2.0 (`testcontainers.version`); on Maven Central (verified 2026-12-02). Runs `apache/kafka` images |
| GitHub Actions | verified in Step 4 | exact tags checked with `git ls-remote` |

### Why Maven over Gradle
Maven is the most common build tool for Spring services in banking and fintech, and a `pom.xml`
is familiar to most Java developers. Builds are declarative and reproducible, and CI caching is simple. Gradle's
build speed doesn't matter for a single-module project.

### Spring Boot 4.x specifics the code must follow
- Spring Framework 7, Spring Security 7, Hibernate 7, Jakarta EE 11.
- Smaller per-feature starters: `spring-boot-starter-webmvc`, `spring-boot-starter-flyway`
  (adding `flyway-core` alone does not turn Flyway on), plus per-feature test starters.
- Jackson 3 (`tools.jackson.*`).
- springdoc-openapi 3.x; Testcontainers 2.x with `@ServiceConnection`.
- JSpecify null-safety (`@NullMarked` per package).
- Virtual threads stay off: with `FOR UPDATE` locking, the DB connection pool is the bottleneck.

## 3. Domain decisions

| # | Decision |
|---|---|
| Currency | IDR only. Each ledger account has a `currency` column fixed to `IDR` (CHECK constraint). |
| Money type | **Never `float`/`double`.** Amounts are `BIGINT` **whole rupiah** in the DB and `long` in Java. ISO 4217 gives IDR 2 decimals, but sen are not used in practice, so the smallest unit used is 1 rupiah. Integers are exact (no rounding, no scale to manage), fast to sum, and `long` holds about 9.2 × 10¹⁸ rupiah. Sums in Java use `Math.addExact`, so an overflow fails instead of wrapping around to a value that looks balanced. If sen were ever needed, the plan is to migrate to integer sen (× 100), still `BIGINT`, rather than switch to `NUMERIC`/`BigDecimal`. **JSON input is strict:** `spring.jackson` disables `accept-float-as-int` and `allow-coercion-of-scalars`, so `100.5`, `1e3` and `"100"` are rejected with `400 MALFORMED_REQUEST` instead of being truncated or coerced. In the other direction, `JsonConfig` makes text fields fail on JSON numbers and booleans (`{"note": 42}` → "Field 'note' must be a string"), and enums fail on numbers (`1` doesn't mean "the second constant"). |
| Wallets | Up to **5 per user**. Each has a public 10-digit `wallet_number` and a status of `ACTIVE` or `FROZEN`. **Limit enforced by the DB:** each wallet takes a `slot` 1–5 with `UNIQUE (owner_id, slot)` and `CHECK (slot BETWEEN 1 AND 5)`, so two concurrent creates can't both pass a count check. The service inserts into the lowest free slot with `ON CONFLICT DO NOTHING` and retries if it loses the race, and returns `422 WALLET_LIMIT_REACHED` when no slot is free. **Wallet number:** 9 random digits (first digit 1–9, `SecureRandom`) plus a **Luhn check digit**, so typos in a transfer's `toWalletNumber` can be rejected before any lookup. The numbers are random, so they reveal neither creation order nor how many wallets exist. `GET /wallets` returns `{"items": [...]}` (≤ 5 items, so no pagination), and each wallet carries its current `balance`. Wallets use `JdbcClient` like the ledger; every query takes the owner id. |
| Wallet locking (Steps 10, 12) | Step 10 adds `GRANT UPDATE (status) ON wallets` (the only `UPDATE` the app gets). Freezing (Step 12) updates `status`; the grant is also what lets a transfer lock its wallets. Lock order in a transfer: **both wallet rows `FOR SHARE`, in ascending id order, then the ledger accounts** via `ledger_lock_account`. A freeze's `UPDATE` waits for in-flight transfers, and a transfer that starts after a committed freeze sees `FROZEN`. Two transfers don't block each other on `FOR SHARE`, and a freeze locks only one wallet row, so there is no lock cycle. |
| Wallet vs ledger | `wallets` (product: owner, number, status) are separate from `ledger_accounts`; each wallet points to exactly one ledger account. System accounts have no wallet. |
| Top-up source | System account `SYS_TOPUP_CLEARING`, allowed to go negative. There is no payment gateway. `POST /wallets/{id}/top-ups {amount}` → `201 {id (journal id), walletId, amount, balance, createdAt}`; one `TOPUP` journal: clearing −amount, wallet +amount. Ownership is checked first (404) and the amount limit second, so the 422 can't be used to probe wallet ids. **Accepted trade-off:** every top-up locks the single clearing account row, so top-ups are serialized system-wide. That's fine at this scale; at volume, the fix would be several clearing accounts (sharded) or not storing a balance for system accounts. |
| Ledger | `journal_transactions` + `ledger_entries`. Each entry holds a **signed amount**: the change it makes to its account's balance (+ in, − out), instead of separate debit/credit columns. The ledger never references users. |
| Balanced journals | Every journal has **≥ 2 entries summing to exactly 0**, at most one entry per account. Checked twice: in `PostingService` (`JournalRules`) before any write, **and** by a `DEFERRABLE INITIALLY DEFERRED` constraint trigger that checks each journal at COMMIT. Raw SQL that skips the service still cannot commit an unbalanced journal. Entries can only be added to a journal created in the same transaction, so balanced pairs can't be slipped into an old journal. |
| Append-only | `BEFORE UPDATE/DELETE/TRUNCATE` triggers reject every change to journals and entries. Mistakes are corrected with a new `REVERSAL` journal (opposite amounts, `reverses_id` → original; `UNIQUE`, so a journal is reversed at most once; a reversal can't itself be reversed). Timestamps are set by the DB. |
| Balance | **Stored balance** in `ledger_accounts.balance`, not `SUM(entries)` on every read. Why: reading a balance stays O(1) as history grows, and the account row is the natural target for the `FOR UPDATE` lock the funds check needs. The cost of a stored balance is that it can drift, so: (1) it is **written only by a DB trigger** on entry insert, in the same transaction; (2) a direct `UPDATE` of the balance is rejected; (3) a CHECK keeps non-system accounts ≥ 0, a backstop to the service's `INSUFFICIENT_FUNDS` check; (4) reconciliation recomputes every balance from the entries. |
| Reconciliation | `ReconciliationService` (one REPEATABLE READ snapshot) checks that each account's stored balance = the sum of its entries, that the sum of all balances = 0, and that every journal sums to 0 with ≥ 2 entries. Exposed to admins at `GET /admin/reconciliation`. It always returns 200 `{balanced, checkedAt, accountsChecked, journalsChecked, totalBalance, unbalancedJournals, mismatchedAccounts[]}`: a failed check is a result, not a request error, and is also logged at ERROR. Users get 403; anonymous callers get 401. It runs after every concurrency scenario. |
| Concurrency tests | `TransferConcurrencyIntegrationTest`, real HTTP through the real connection pool, all requests released at once: (1) **50 transfers A↔B** in both directions, more than either side can always cover, repeated 3×; (2) **double spend**: 20 × 1,000 from a wallet holding 5,000 → exactly 5 succeed; (3) **ring A→B→C→A** (60 transfers) plus 15 top-ups at the same time. Each response must be 201 or a clean `422 INSUFFICIENT_FUNDS`; a deadlock would show as a 500. Balances must equal what the successful responses imply, none may be negative, `pg_stat_database.deadlocks` must not grow, and the ledger must reconcile. **Proven able to fail:** with the lock ordering removed from `PostingService`, 4 of the 5 runs fail with 500s from PostgreSQL deadlocks (the one-directional double-spend run can't deadlock and still passes). |
| Ledger access | Plain SQL (`JdbcClient`) in the `ledger` package, not JPA: every statement is visible, and no persistence context can cache a balance that the trigger has already changed. |
| Database roles | **Two roles.** Flyway migrates as the **owner** (`POSTGRES_USER`/`POSTGRES_PASSWORD`, `spring.flyway.user`). The app connects as a **least-privilege role** (`POSTGRES_APP_USER`, default `walletledger_app`, with `POSTGRES_APP_PASSWORD`), created by `V4__app_role.sql`: no superuser, `CREATEROLE`, `CREATEDB`, replication or `BYPASSRLS`; owns nothing; not a member of the owner role. It gets `SELECT, INSERT` on its tables (`users`, the three ledger tables, `wallets`, `transfers`, `wallet_status_events`, `idempotency_keys`, `outbox_events`), never `TRUNCATE`, and `UPDATE`/`DELETE` nowhere, with exactly **three exceptions**, all tested in `AppDatabaseRoleIntegrationTest`: (1) **`UPDATE (status)` on `wallets`** (that one column only; V6). The admin freeze/unfreeze writes it, and a transfer or top-up locks its wallet rows with `SELECT … FOR SHARE`, which PostgreSQL only allows with `UPDATE` on at least one column. (2) **`DELETE` on `idempotency_keys`** (V8). Expired keys are purged hourly and deleted when a key is reused after expiry; that table has no `UPDATE` and holds no money. (3) **`UPDATE (published_at)` on `outbox_events`** (that one column only). V9 gave the app `INSERT` only; V10 adds the `SELECT` and `UPDATE (published_at)` the outbox publisher needs. The V9 trigger still allows only setting `published_at` once, from null, for the app and the owner alike; the app cannot delete or truncate events. The ledger tables (`ledger_accounts`, `journal_transactions`, `ledger_entries`) and `transfers` never get `UPDATE` or `DELETE`. So it cannot `ALTER TABLE … DISABLE TRIGGER`, drop triggers, `SET session_replication_role`, create tables or temp tables, or read the Flyway history. The two writes the ledger itself needs run with the owner's rights through `SECURITY DEFINER` functions with a pinned `search_path`: the balance trigger, and `ledger_lock_account(id)`, because `SELECT … FOR UPDATE` would otherwise need `UPDATE`. The migration creates the role `NOLOGIN`. Secrets never go in migrations, so a Flyway `afterMigrate` callback sets `LOGIN` and the password from the environment at every startup; PostgreSQL quotes both values via `format('%I', '%L')`. Startup fails if the app password is blank or the app user equals the owner. **Rule:** every later migration that adds a table also grants the app only what it needs on it. |
| Outbox | Wallet events follow the contract in wallet-risk-service's `docs/events.md` (v1). Table `outbox_events` (V9): `event_id` (UUIDv7, the contract's `eventId`), `event_type`, `schema_version`, `wallet_id` (the Kafka key: the topped-up wallet, or the sender of a transfer), `value` (the full message as `jsonb`), `occurred_at`, `created_at`, `published_at` (null until published). Each successful top-up writes one `TopUpCompleted` row and each transfer one `TransferCompleted` row, **in the same transaction as the posting** (`OutboxEvents`, `Propagation.MANDATORY`), so a failed or rolled-back posting leaves no row, and an idempotent replay doesn't run the posting and writes none. The JSON is built in SQL from the rows just posted (journal, entries, transfer), never from the request: ids, amounts and times only, no names, emails, wallet numbers or notes. `occurredAt` is the journal's `created_at` in UTC with milliseconds and a `Z`. CHECK constraints tie the columns to the envelope (`eventId`, `eventType`, `schemaVersion`, `walletId`). A trigger rejects `DELETE`, `TRUNCATE` and every `UPDATE` except setting `published_at` once from null, for the owner too. A partial index on `event_id WHERE published_at IS NULL` is the publisher's queue: `event_id` is generated after the posting's ledger locks are taken, so for each wallet it follows commit order (`created_at` is the transaction start and does not). **Reversals emit no event in v1:** the contract has no type for them. |
| Outbox publisher | **Off by default** (`OUTBOX_PUBLISHER_ENABLED=false`): no Kafka client is created and the app never connects to Kafka, so compose, `scripts/demo.sh` and the CI e2e job are unchanged. When on (`KAFKA_BOOTSTRAP_SERVERS` required), a scheduled poller (`app.outbox.publisher.*`: batch 100, poll every 500 ms) runs **one transaction per batch**: `pg_try_advisory_xact_lock` (skip the tick if another instance holds it) → read up to `batch-size` unpublished rows `ORDER BY event_id` → send each to `wallet.transfers` with key = `wallet_id` and value = the stored JSON (`value::text`, byte for byte) → wait until **every** send is acknowledged → set `published_at` → commit. Plain `kafka-clients` producer (not Spring Kafka): idempotent, `acks=all`, at most 5 requests in flight (so a wallet's records keep their order through client retries), send timeout 10 s. **Topic auto-creation:** the Java producer has no setting for it (`allow.auto.create.topics` is consumer-only); it is off on the broker (`auto.create.topics.enable=false`, as in wallet-risk-service), and a test shows that a missing topic fails the batch and is not created. **Failures:** if Kafka is down or any send fails, the batch rolls back (its rows stay unpublished), the error is logged without any event value, and polling backs off exponentially (1 s doubling to 30 s) before trying again; a row is never skipped or dropped. A crash between the acknowledgement and the commit republishes the row: delivery is **at least once**, and consumers dedupe by `eventId`. The poller runs on a scheduler thread (pool of 3), never on a request thread, so the API keeps working while Kafka is down. **Why an advisory lock and not `FOR UPDATE SKIP LOCKED`:** with SKIP LOCKED, two instances would take different batches at the same time, and a newer batch could reach Kafka before an older one, putting one wallet's events out of order. With the lock, only one batch is in flight across all instances; throughput is bounded by one publisher, which is enough here. **Proven able to fail:** with SKIP LOCKED and no lock, `twoPublishersNeverPublishOneWalletsEventsOutOfOrder` fails (3 runs out of 3). **Backlog:** the unpublished count and the age of the oldest row are logged every minute (`outboxBacklog`, `outboxOldestAgeSeconds`); readiness does not depend on it. |
| Locking | Pessimistic row locks on every ledger account in a journal, **always taken in ascending id order** (PostgreSQL's `uuid` order, `JournalRules.LOCK_ORDER`) so concurrent postings can't deadlock. The app role has no `UPDATE` on `ledger_accounts` (its only `UPDATE` anywhere is `wallets.status`; see Database roles), so it can't run `SELECT … FOR UPDATE` on ledger rows itself. Instead `PostingService` calls **`ledger_lock_account(id)`** (V4) once per account, in that order. This is a `SECURITY DEFINER` SQL function with a pinned `search_path` that runs `SELECT … FOR UPDATE` as the owner. Its row lock belongs to the caller's transaction, so it is released at COMMIT/ROLLBACK like any other. Only the app role may `EXECUTE` it. Transfers (Step 10) add no locking code of their own: they post through `PostingService`, so the same function and the same order apply to top-ups, transfers and reversals. **Rejected alternatives:** a column-level `GRANT UPDATE (…)` would let the app write that column (it would only be stopped by a trigger), which undoes "no `UPDATE` on the ledger". Advisory locks aren't tied to rows: every writer must remember to take them, the 64-bit key would have to be hashed from the uuid (collisions), and raw SQL would skip them. A `SECURITY DEFINER` function for the whole posting would move the business rules and the `INSUFFICIENT_FUNDS` handling into PL/pgSQL. |
| Idempotency | `Idempotency-Key` header required on top-up and transfer (1–255 characters of `A-Z a-z 0-9 . _ : -`; a UUID is recommended; else `400 IDEMPOTENCY_KEY_INVALID`). Keys are scoped per user: table `idempotency_keys`, PK `(user_id, idempotency_key)`. The server stores a SHA-256 **fingerprint** (method + concrete path + canonical JSON of the parsed body, so formatting and field order don't matter but values do) and the saved response, written **in the same DB transaction** as the money movement. **Flow, in one transaction:** (1) `pg_try_advisory_xact_lock` on a 64-bit hash of (user, key); if it's held, the first request is still running → `409 IDEMPOTENCY_KEY_IN_USE`, immediately, without waiting; (2) an unexpired stored row with the same fingerprint → replay the saved body with the same status, plus `Idempotent-Replayed: true`; a different fingerprint → `422 IDEMPOTENCY_KEY_REUSED`; (3) otherwise run the operation and insert the row before commit. **Only successes are stored:** a failed request (404, 422 insufficient funds, …) rolls back with no row, so the same key can be retried, and failed ownership checks never leave idempotency rows. Keys expire after 24 hours (`app.idempotency.ttl`): an expired row is deleted when its key is reused, and an hourly job purges the rest. The app gets `DELETE` on this table only, never on the ledger. The PK is the last-resort guard: had two requests both got past the lock, the loser's whole transaction, money included, rolls back and it gets 409. Proven by bug injection: with the lock check skipped, the in-flight 409 test fails (the retry blocks instead), while the concurrent-retry test still moves money exactly once thanks to the PK. |
| Business rules | Amount > 0; a single top-up ≤ 50,000,000 IDR (`app.limits.max-top-up-amount`, `422 AMOUNT_LIMIT_EXCEEDED`); a single transfer ≤ 50,000,000 IDR (`app.limits.max-transfer-amount`); `422 INSUFFICIENT_FUNDS`; transfers to the same wallet are rejected (`422 SAME_WALLET`); frozen wallets can't send, receive transfers or be topped up (`422 WALLET_FROZEN`). No daily limits, no fees. |
| Freeze / unfreeze | `POST /admin/wallets/{id}/freeze` and `/unfreeze` with a required `{"reason"}` (1–200 characters, no control characters). Admin only: users get 403, even on their own wallet. They return `{id, ownerId, walletNumber, status, balance, changed}`. They are **idempotent**: repeating the current status returns 200 with `changed: false` and writes nothing. A real change updates `wallets.status` (the app's only `UPDATE` privilege) and inserts an audit row in **`wallet_status_events`** (wallet, status, admin id, reason, time; append-only, `SELECT, INSERT` only) in the same transaction. A frozen wallet keeps its balance and stays visible to its owner. **Serialization with money movement:** transfers and top-ups take `FOR SHARE` on their wallet rows before posting, and the freeze's `UPDATE` takes the row lock. So a freeze waits for in-flight postings, and any posting that starts after the freeze commits sees `FROZEN`. Tested with a freeze fired in the middle of 30 concurrent transfers: every response is 201 or `WALLET_FROZEN`, balances add up, and the ledger reconciles. **The lock itself is tested directly** (`WalletLockIntegrationTest`, no test hooks in production code). Transaction 1, on its own app-role connection, calls the production `WalletRepository.lockShared` that top-ups and transfers use, and stays open. The freeze (`updateStatus`) in transaction 2, with `SET LOCAL lock_timeout = '1s'`, fails with `55P03 lock_not_available`. After transaction 1 commits, the same freeze succeeds. Two `lockShared` calls on the same wallet don't block each other. Checked that it can fail: with `FOR SHARE` removed from the query, the freeze goes straight through and the test fails. |
| Transfers | `POST /transfers {fromWalletId, toWalletNumber, amount, note?}` → `201` + `Location`. Order of checks: source owned by the caller (else 404, first, so foreign ids can't be probed) → `toWalletNumber` has a valid Luhn digit (else `400 VALIDATION_FAILED` on that field, before any lookup) → destination exists (`422 RECIPIENT_NOT_FOUND`) → not the same wallet → amount limit → under lock: not frozen → funds. The journal (`TRANSFER`) and a `transfers` row (same id, append-only via trigger) are written in one transaction. The note is optional: ≤ 140 characters, no control characters, stripped, and blank means none. Transfers between a user's own wallets are allowed. **Views:** `GET /transfers/{id}` returns `{id, direction, walletId, fromWalletNumber, toWalletNumber, amount, note, createdAt}`. `walletId` is always the **caller's own** wallet in the transfer (source if `OUTGOING`, destination if `INCOMING`). The other side appears only as a wallet number, never as an id, owner or balance. The visibility rule is in the SQL `WHERE` clause; anyone else gets 404. |
| IDs | UUIDv7. |

## 4. Security & ownership

- Register and login return an **RS256 access JWT valid for 15 minutes**, issued and validated by
  Spring Security's OAuth2 resource-server support (no hand-written filter). No refresh tokens;
  they are listed as future work.
- Tokens carry `iss`, `aud`, `sub` (user id), `iat`, `nbf`, `exp`, `jti` and `roles`. The decoder
  accepts only RS256 and checks the signature, `exp`/`nbf` (60 s clock skew), `iss` and `aud`.
  Every rejected token gets the same `401 UNAUTHORIZED` ProblemDetail with `WWW-Authenticate:
  Bearer`. The signing key comes from `JWT_PRIVATE_KEY` (PKCS#8, ≥ 2048 bits); if it is blank, a
  temporary key is generated with a warning.
- Passwords are hashed with **Argon2id** at the OWASP minimum settings (m = 19 MiB, t = 2, p = 1),
  stored as `{argon2}…` via a `DelegatingPasswordEncoder` so they can be upgraded later.
  Passwords and tokens are never logged: request and settings classes redact them in
  `toString()`, and tests check the captured log output.
- Login returns the same `401 INVALID_CREDENTIALS` for an unknown email and a wrong password.
  For an unknown email it still checks the password against a dummy hash, so both take about the
  same time. Accepted trade-off: register returns `409 EMAIL_ALREADY_REGISTERED`, which does
  reveal whether an email exists. The fix (rate limiting or email verification) is out of scope.
- Roles: `USER` and `ADMIN`. The admin user is created at startup from `ADMIN_EMAIL` /
  `ADMIN_PASSWORD`. Startup fails if the password is missing or not 12–128 characters, and the
  error never includes the value. Creation is idempotent (`INSERT … ON CONFLICT DO NOTHING`):
  restarting never duplicates the admin or resets its password.
- **Ownership rule.** A user can only read or use their own resources:
  - `GET /wallets/{id}`, `POST /wallets/{id}/top-ups`, `GET /wallets/{id}/transactions`: caller
    must own the wallet.
  - `POST /transfers`: caller must own the **source** wallet. The destination is addressed by
    `toWalletNumber`.
  - `GET /transfers/{id}`: caller must own the **source or destination** wallet. The recipient's
    view shows only the sender's wallet number and the note, never the sender's wallet id or
    balance.
- Resources the caller doesn't own return **`404 RESOURCE_NOT_FOUND`**, **not 403**. The body
  is identical to the one for an id that doesn't exist, so ids can't be probed.
  Queries always filter by owner (`findByIdAndOwnerId`). The code never loads the row first and
  then checks the owner.
- Admins get **no** bypass on user endpoints. Admin powers exist only under `/api/v1/admin/**`.
- **Ownership integration tests** (required for every endpoint above): user B calls with user A's
  id → 404, with a body that matches the 404 for a random UUID. For money endpoints, the test also
  asserts that no ledger entries or idempotency rows were written. Transfer visibility is tested for
  both sender and recipient.

## 5. API

```
POST /api/v1/auth/register        POST /api/v1/auth/login
GET  /api/v1/me
POST /api/v1/wallets              GET  /api/v1/wallets
GET  /api/v1/wallets/{id}
POST /api/v1/wallets/{id}/top-ups          (Idempotency-Key)
POST /api/v1/transfers                     (Idempotency-Key)  {fromWalletId, toWalletNumber, amount, note}
GET  /api/v1/transfers/{id}
GET  /api/v1/wallets/{id}/transactions?cursor=&limit=&type=&from=&to=
POST /api/v1/admin/wallets/{id}/freeze     POST /api/v1/admin/wallets/{id}/unfreeze
GET  /api/v1/admin/reconciliation
```

- History uses **cursor pagination** on `(created_at, id)`, newest first, with a `type` filter
  (`TOPUP` / `TRANSFER_IN` / `TRANSFER_OUT`) and a date range.
  - **Source:** the wallet's ledger entries, joined with their journal (type) and, for transfers,
    the `transfers` row (other side's wallet number, note). Each item is `{id (top-up/transfer
    id), type, amount (signed: + in, − out), counterpartyWalletNumber?, note?, createdAt}`. The
    other side appears only as a wallet number. The response is `{items, nextCursor}`;
    `nextCursor` is null on the last page.
  - **Keyset, not OFFSET:** `WHERE (created_at, id) < (cursor)`, `ORDER BY created_at DESC, id
    DESC`, served by the index `ledger_entries_account_idx`. One extra row is fetched to know if
    another page exists. The cursor is opaque base64url (`v1:<epoch-micros>:<entry-id>`). It only
    marks a position: the wallet and filters always come from the request, so a forged or foreign
    cursor reveals nothing. A bad cursor gets `400 MALFORMED_REQUEST "Invalid cursor"`.
  - **Parameters:** `limit` 1–100 (default 20); `type` is one of the enum values; `from`
    (inclusive) and `to` (exclusive) are ISO-8601 instants, offsets allowed (URL-encode `+`).
    `from` must be before `to`. The wallet must be the caller's (404 otherwise, checked first;
    admins get no bypass). Frozen wallets keep their history.
  - **Consistency while new money moves:** entries are append-only and keyed by an immutable sort
    key, so a walk never repeats an item, and every item that existed before the walk appears
    exactly once, in order. New items appear only if they commit before the first page;
    afterwards they are newer than the cursor and are picked up by the next walk from the top. Tested with
    transfers running continuously in both directions during the walk. A deliberately off-by-one
    cursor (`<=`) fails three tests.
  - **Known nuance:** `created_at` is the posting transaction's start time. A transaction that
    started before an already-served page but committed after it would land behind the cursor and
    show up only on a fresh walk. Transactions here are short, so this window is milliseconds.
- Errors use RFC 9457 `ProblemDetail` with a stable `code` field. An unreadable body is always
  `400 MALFORMED_REQUEST`. Invalid JSON gets "Request body is missing or not valid JSON". Valid
  JSON with a wrong field type gets a field-specific detail, e.g. "Field 'amount' must be a whole
  number" or "Field 'lines[1].amount' is out of range". The rejected value is never echoed back.
- OpenAPI/Swagger UI at `/swagger-ui.html`, with a bearer security scheme.
  - `GET /` returns a `302` to `/swagger-ui.html`, so a bare host URL (such as a forwarded
    Codespaces port) opens Swagger UI. The security config permits exactly `GET /`; `POST /`
    and every other path keep their rules. It is `@Hidden` from the OpenAPI document.
    `RootRedirectIntegrationTest` covers the redirect, that a protected endpoint without a token
    still gets 401, that `POST /` gets 401, and that `/` stays out of the document.
  - `OpenApiConfig` defines a `bearerAuth` scheme (HTTP bearer, JWT) applied globally; register
    and login opt out with an empty `@SecurityRequirements`. It also defines one `Problem` schema
    (RFC 9457 plus `code`, which lists every `ErrorCode`, `requestId` and `errors[]`), and a
    customizer that adds the standard errors to every operation **by rule**: 400 if it takes
    input, 401 if secured, 403 under `/admin/`, 404 on `{id}` paths, and 500 always. Each has an
    example matching its own status and code, so a new endpoint can't forget them.
  - Per endpoint: tags in a fixed order (Auth, Users, Wallets, Top-ups, Transfers, History,
    Admin), a summary, an explicit `operationId` (stable client method names), `201` on creates,
    endpoint-specific 401/409/422 with the codes they can return, a **required**
    `Idempotency-Key` header and the `Idempotent-Replayed` response header on money endpoints,
    and request examples. Success bodies are `application/json`; Swagger UI keeps the token
    across reloads (`persist-authorization`).
  - `OpenApiDocumentIntegrationTest` pins all of this down. It was also checked in a real
    browser: Authorize with a JWT, then `GET /me` returns 200, still 200 after a reload; with an
    expired token the bearer is sent and the API correctly returns 401.

## 6. Engineering

- **Coordinates:** groupId `io.github.fatahillah`, artifactId `wallet-ledger-api`, base package
  `io.github.fatahillah.walletledger`.
- **Structure:** packages by feature under the base package (`auth`, `wallet`, `ledger`,
  `transfer`, `idempotency`, `common`), each with its own controller, service and repository. Spring Data JPA; Flyway owns
  the schema (`ddl-auto=validate`).
- **Observability:** Actuator `health` and `info` only; Spring Boot structured JSON logs;
  `X-Request-Id` added to every log line (MDC) and echoed in the response.
- **Tests:** written in the same step as the code. Unit tests for the posting rules; Testcontainers
  integration tests with one shared container. Separate steps for the concurrency and idempotency
  tests.
- **CI (GitHub Actions):** `./mvnw verify` (Testcontainers), JaCoCo report, Spotless check,
  and the private-key scan.
  - An **end-to-end job** starts the real stack with `docker compose up --build --wait` and runs
    `scripts/demo.sh` against it. That build is also the Docker image check (no push); a separate
    `docker build` job was removed as a duplicate.
  - It uses no GitHub secrets. The job generates a throwaway `.env`: three random passwords and a
    fresh 2048-bit RSA key in PKCS#8 DER/base64, so no PEM header exists anywhere. The values are
    masked in the log, and the file is `chmod 600`.
  - On failure it prints `docker compose logs`; it always runs `docker compose down -v`. It uses
    only the already-pinned `actions/checkout`.
  - The job caught a real bug: `.env.example`'s key command (`genpkey -outform DER`) produced
    PKCS#1, which the app rejects. It now pipes through `openssl pkcs8 -topk8 -nocrypt`.
- **Docker:** multi-stage build (Temurin 21 JDK → JRE, exact tags in Section 2), Spring Boot
  layered jar, non-root user, healthcheck. Compose starts the app only after Postgres is healthy.
  The app is on `:8080`.
- **Demo:** migrations contain no demo data. `docs/demo.http` and `scripts/demo.sh` walk through
  register → wallets → top-up → transfer → repeat the transfer with the same key → history.
  - `scripts/demo.sh` needs only bash and curl, so no jq or python. It waits for readiness and
    asserts every status and key field (39 checks): replay without double spend, reused key → 422,
    insufficient funds, a decimal amount, the recipient's view, ownership 404s, two history pages,
    and admin reconciliation plus freeze/unfreeze. It reads `ADMIN_PASSWORD` from `.env` without
    executing the file, and stops at the first surprise with the response body and exit 1.
    Every run registers new users, so it can be re-run.
  - `docs/demo.http` is the same flow for IntelliJ's HTTP Client; response handlers carry
    tokens, ids and the cursor forward. It never holds a secret: `base`, `adminEmail` and
    `adminPassword` come from the `local` environment. `docs/http-client.env.json` (committed)
    has an empty `adminPassword`; `docs/http-client.private.env.json` (git-ignored, created by
    each user) holds the real one and overrides it.
  - Verified from a fresh clone: `cp .env.example .env` (fill in the 3 passwords) →
    `docker compose up --build -d --wait` → `./scripts/demo.sh` passes, twice in a row.
- **Language:** English everywhere.

## 7. Steps

Each step is done when `./mvnw verify` passes (from Step 1 on) and its manual checks pass. Then
work stops for review and the author's commit.

| # | Step | Key verification |
|---|---|---|
| 0 | `docs/PLAN.md` + `.gitignore` | Read the plan; `git status` shows `.idea/` is ignored |
| 1 | Maven skeleton: Boot 4.2.0, Java 21, `mvnw` pinned to 3.10.2, Spotless, springdoc compatibility check, `/actuator/health` | `./mvnw -v`, `./mvnw verify`, `curl :8080/actuator/health` |
| 2 | Postgres `18.7-alpine` in compose, Flyway setup, Testcontainers base test (`@ServiceConnection`), same-image-tag check; `.env.example` | `docker compose up -d postgres`, Flyway history table exists, tests green |
| 3 | Dockerfile + app service in compose | `docker compose up --build` → health UP; container runs as non-root |
| 4 | GitHub Actions: verify + JaCoCo + Spotless + docker build + private-key scan (action tags verified) | Push a branch → green; a test file containing `BEGIN PRIVATE KEY` → red |
| 5 | Error handling (`ProblemDetail` + codes), `X-Request-Id`, JSON logs | curl an unknown route → ProblemDetail body + request id header |
| 6 | Users, register/login, RS256 JWT (key from env or generated for dev), roles, admin from env | Register/login via curl; `/me` returns 401 without a token and 200 with one |
| 7 | Ledger core: accounts, journals, append-only trigger, posting service (journal must sum to 0), system clearing account | Unit + integration tests; `UPDATE ledger_entries` fails in psql |
| 8 | Wallets: create/list/get, wallet number, max 5, **ownership 404 tests** | 6th wallet rejected; B gets 404 on A's wallet |
| 9 | Top-up posting + ownership tests | Balance changes; journal sums to 0; B can't top up A's wallet |
| 10 | Transfers via `PostingService` (ordered row locks through `ledger_lock_account`, see Locking), business rules, `GET /transfers/{id}`, sender/recipient visibility tests | Insufficient funds → 422; a third user gets 404 |
| 11 | Concurrency test (50 parallel A↔B transfers) + admin reconciliation endpoint | No deadlocks, no negative balance, reconciliation OK |
| 12 | Admin freeze/unfreeze + rules | Frozen wallet can't send or receive; non-admin gets 403 on `/admin/**` |
| 13 | Idempotency keys (top-up + transfer), concurrent retry tests | Same key twice → one journal; changed body → 422; key still running → 409 |
| 14 | History: cursor pagination + filters + ownership tests | Page through with no duplicates/gaps while new transfers arrive |
| 15 | OpenAPI polish: bearer auth, examples, error schemas | Swagger UI "Authorize" → call endpoints |
| 16 | `docs/demo.http`, `scripts/demo.sh`, README (run, architecture diagram, design decisions) | Fresh clone → `cp .env.example .env` → `docker compose up --build` → `scripts/demo.sh` passes |

## 8. Out of scope / future work

Refresh tokens and logout, multi-currency, fees and daily limits, payment-gateway top-ups,
withdrawals, live hosting, Prometheus/Grafana, Maven 4, and PostgreSQL 19.