# wallet-ledger-api

[![CI](https://github.com/fatah-illah/wallet-ledger-api/actions/workflows/ci.yml/badge.svg)](https://github.com/fatah-illah/wallet-ledger-api/actions/workflows/ci.yml)
[![Open in GitHub Codespaces](https://github.com/codespaces/badge.svg)](https://codespaces.new/fatah-illah/wallet-ledger-api?quickstart=1)

A Java 21 + Spring Boot 4 REST API for IDR wallets backed by a double-entry ledger.
Demonstrates patterns used in banking/fintech backends: JWT-authenticated users, wallets,
top-ups and transfers posted to an append-only ledger that the database itself keeps balanced,
idempotent money endpoints, deadlock-free concurrent transfers, a least-privilege database role,
and cursor-paginated history.

Everything runs locally with Docker; there is no hosted instance.

## Try it in your browser

Click **Open in GitHub Codespaces** above, then **Create codespace**. It runs on **your own**
GitHub account's Codespaces quota (personal accounts include a free monthly allowance). Stop or
delete the codespace when you're done.

- **VS Code asks whether to trust the folder:** choose **Trust Folder & Continue**, so the setup
  scripts can run.
- **First start takes a few minutes.** The codespace creates its own `.env`, with random passwords
  and a fresh JWT key (git-ignored, never committed), then builds and starts the stack.
- **Swagger UI opens in a new tab** (forwarded port 8080). The port is private to you by default.
  If your browser blocks that tab, open it from the **Ports** tab instead: port **8080**, globe
  icon.
- **Admin password:** run `cat .env` (or `grep ADMIN_PASSWORD .env`) in the codespace terminal.
  Log in as `admin@walletledger.local`.
- **Walkthrough:** run `./scripts/demo.sh` in the same terminal.

## Quick start

You need **Docker** with Compose v2. A JDK 21 is only needed to build or test outside Docker.

```bash
git clone https://github.com/fatah-illah/wallet-ledger-api.git
cd wallet-ledger-api
cp .env.example .env
```

Open `.env` and fill in the three required values (any strings; for example from
`openssl rand -hex 16`):

| Variable | What it is |
|---|---|
| `POSTGRES_PASSWORD` | Database **owner** password; only Flyway migrations use it |
| `POSTGRES_APP_PASSWORD` | Password of the least-privilege role the app connects as (use a different value) |
| `ADMIN_PASSWORD` | Password of the admin account created on first start (12–128 characters) |

Then start everything and run the walkthrough:

```bash
docker compose up --build -d --wait   # PostgreSQL 18 + the app on http://localhost:8080
./scripts/demo.sh                     # ~40 checks: register → wallets → top-up → transfer → retry → history → admin
```

- **Swagger UI:** <http://localhost:8080> (the root redirects to it). Register or log in, click
  **Authorize**, paste the `accessToken`, and call any endpoint. Money endpoints need an
  `Idempotency-Key` header (any UUID).
- **Step by step:** [`docs/demo.http`](docs/demo.http) runs the same flow request by request in
  IntelliJ IDEA's HTTP Client (see below).
- **Stop:** `docker compose down` (add `-v` to also delete the database volume).

### Running `docs/demo.http`

The file holds no values of its own; it reads them from the **`local`** environment:

- [`docs/http-client.env.json`](docs/http-client.env.json) (committed) sets `base`,
  `adminEmail`, and an **empty** `adminPassword`.
- `docs/http-client.private.env.json` (**git-ignored**, you create it) holds the real admin
  password and overrides the committed value. Only the admin requests (step 8) need it:

  ```json
  {
    "local": {
      "adminPassword": "the ADMIN_PASSWORD from your .env"
    }
  }
  ```

Open `docs/demo.http`, choose the `local` environment in the editor's environment selector, and
run the requests from top to bottom. Never put the password in `demo.http` or in
`http-client.env.json`; both are committed.

## API at a glance

All under `/api/v1`. Amounts are **whole rupiah as JSON integers**. Errors are RFC 9457 problem
details with a stable `code` and the call's `requestId`.

| Endpoint | Who | Notes |
|---|---|---|
| `POST /auth/register`, `POST /auth/login` | anyone | return a 15-minute RS256 access token |
| `GET /me` | user | |
| `POST /wallets`, `GET /wallets`, `GET /wallets/{id}` | owner | up to 5 wallets, each with a 10-digit number (Luhn check digit) |
| `POST /wallets/{id}/top-ups` | owner | **Idempotency-Key required**; ≤ 50,000,000 per top-up |
| `POST /transfers`, `GET /transfers/{id}` | sender / recipient | **Idempotency-Key required** on POST; destination by wallet number |
| `GET /wallets/{id}/transactions?cursor=&limit=&type=&from=&to=` | owner | newest first, cursor-paginated |
| `POST /admin/wallets/{id}/freeze`, `…/unfreeze` | admin | reason required, audited |
| `GET /admin/reconciliation` | admin | recomputes every balance from the ledger |

Someone else's wallet or transfer is a `404`, identical to one that doesn't exist, so ids can't be
probed. The full contract is in Swagger UI (`/v3/api-docs`).

## Architecture

```mermaid
flowchart LR
    client([Client]) -->|JSON + Bearer JWT| filters

    subgraph app [Spring Boot app]
        direction LR
        filters["RequestIdFilter<br/>Spring Security<br/>(RS256 JWT, roles)"] --> controllers
        controllers["Controllers<br/>auth · wallets · top-ups<br/>transfers · history · admin"]
        controllers --> idem["IdempotencyService<br/>per-key lock, stored result"]
        idem --> money["TopUpService<br/>TransferService"]
        controllers --> wallets["WalletService<br/>owner-scoped queries"]
        money --> wallets
        money --> posting["PostingService<br/>balanced journals,<br/>ordered row locks"]
        controllers --> recon["ReconciliationService"]
    end

    subgraph db [PostgreSQL 18]
        direction TB
        tables[("users · wallets · transfers<br/>journal_transactions · ledger_entries<br/>ledger_accounts · idempotency_keys")]
        guards["Triggers & constraints:<br/>append-only, journals sum to 0,<br/>balance written only by trigger"]
    end

    wallets & posting & idem & recon -->|"app role:<br/>SELECT / INSERT only"| tables
    flyway["Flyway migrations"] -->|owner role| tables
    tables --- guards
```

What happens inside one transfer, all in **one database transaction**:

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as API
    participant DB as PostgreSQL
    C->>A: POST /transfers (Idempotency-Key: K)
    A->>DB: pg_try_advisory_xact_lock(user, K)
    alt another request with K is still running
        A-->>C: 409 IDEMPOTENCY_KEY_IN_USE
    end
    A->>DB: stored result for (user, K)?
    alt same request seen before
        A-->>C: 201, original body + Idempotent-Replayed: true
    end
    A->>DB: source wallet owned by caller? (else 404)
    A->>DB: both wallets FOR SHARE, in id order (frozen? → 422)
    A->>DB: both ledger accounts locked, in id order (funds? → 422)
    A->>DB: INSERT journal + 2 entries (trigger updates balances), transfer row, idempotency row
    A->>DB: COMMIT (deferred check: journal sums to 0)
    A-->>C: 201 Created
```

## Design decisions

Each point is tested; [`docs/PLAN.md`](docs/PLAN.md) has the full reasoning.

| Topic | Decision | Why |
|---|---|---|
| **Money** | `BIGINT` whole rupiah in the database, `long` in Java, never `float`/`double`. JSON input is strict: `100.5`, `1e3` and `"100"` are rejected, not truncated or coerced. | Exact arithmetic with no rounding; sen are not used in practice. Overflow fails (`Math.addExact`) instead of wrapping around. |
| **Double entry** | A journal has ≥ 2 signed entries that sum to exactly 0. This is checked in `PostingService` **and** by a deferred constraint trigger at COMMIT. | A bug in code, or a hand-written SQL statement, still can't store an unbalanced journal. |
| **Append-only ledger** | Triggers reject `UPDATE`/`DELETE`/`TRUNCATE` on journals and entries. Mistakes are corrected with a new reversing journal. | History can't be rewritten; every balance can be explained. |
| **Balances** | A stored balance per account, written **only** by a trigger on entry insert. A direct `UPDATE` is rejected. An admin reconciliation recomputes every balance from the entries. | O(1) reads and a natural row to lock, without risking silent drift. |
| **Least-privilege DB role** | Flyway migrates as the owner. The app connects as a role with only `SELECT`/`INSERT`, plus two narrow exceptions: `UPDATE` on the single column `wallets.status` (freeze, and the `FOR SHARE` wallet lock needs it) and `DELETE` on `idempotency_keys` (purging expired keys). It never gets `UPDATE`/`DELETE` on the ledger or on transfers. It owns nothing and can't disable triggers. Its password is set at startup, never stored in a migration. | Even a compromised app can't edit or erase the ledger. |
| **Concurrency** | Pessimistic row locks, always taken in one global order: wallets `FOR SHARE`, then ledger accounts in PostgreSQL uuid order. Ledger rows are locked through a narrow `SECURITY DEFINER` function, because the app has no `UPDATE` on the ledger. | No deadlocks and no double spend. Tests run 50 parallel transfers, a double-spend race and a ring; a deliberately unsorted lock order makes them fail with PostgreSQL deadlocks. |
| **Idempotency** | `Idempotency-Key` is required on top-ups and transfers and scoped per user. A fingerprint of the request plus the response is stored in the **same transaction** as the money movement. Same key and request → replay; different request → 422; still running → 409. Only successes are stored; keys expire after 24 h. | A retried request can never move money twice. |
| **Ownership** | Every user query filters by owner in SQL. Other people's resources return 404, not 403. Admins have no bypass on user endpoints. | Ids can't be probed, and code can't load a row and then forget to check its owner. |
| **Wallet limit** | `UNIQUE (owner_id, slot)` with slots 1–5. | Two concurrent creates can't both pass a count-then-insert check. |
| **Auth** | RS256 JWT, 15 minutes, `iss`/`aud`/`exp` validated by Spring Security. Passwords are hashed with Argon2id. Unknown email and wrong password give the same 401. | Standard, auditable building blocks; no hand-written token code. |
| **History** | Keyset pagination on `(created_at, id)` with an opaque cursor, read from the ledger entries themselves. | No duplicates or gaps while new money moves, and history always matches the balance. |
| **Errors & tracing** | RFC 9457 problem details with a stable `code`, plus `X-Request-Id` in every response and JSON log line. Secrets and tokens are never logged. | Clients branch on codes, and support can find any request in the logs. |

## Testing

```bash
./mvnw verify   # 246 tests on a real PostgreSQL (Testcontainers; Docker must be running),
                # plus formatting (Spotless) and coverage (JaCoCo: target/site/jacoco)
```

- **Integration tests over real HTTP** for every endpoint, including the ownership rules (404s,
  identical bodies, nothing written).
- **Database guards** tested with raw SQL, as the owner and as the app role.
- **Concurrency suites:** 50 parallel transfers, a double-spend race, a ring with top-ups, and
  concurrent idempotent retries. Every response must be a success or a clean business error,
  balances must match, and the ledger must reconcile.
- **Bug-injection checks** (re-run by hand and recorded in `PLAN.md`): removing the lock ordering,
  `FOR SHARE`, the idempotency lock or the strict cursor comparison each makes specific tests fail.

CI (GitHub Actions) runs `./mvnw verify` and fails if any file contains a private key. An
end-to-end job builds the Docker image, starts the stack with `docker compose`, and runs
`scripts/demo.sh` against it. Its passwords and JWT key are generated inside the job, so it needs
no repository secrets. On failure it prints the container logs, and it always tears down with
`down -v`.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `POSTGRES_PASSWORD` | *(required)* | owner password (migrations) |
| `POSTGRES_APP_PASSWORD` | *(required)* | app role password |
| `ADMIN_PASSWORD` | *(required)* | admin account created on first start (not reset later) |
| `JWT_PRIVATE_KEY` | *(blank)* | PKCS#8 RSA key, base64. Blank = a temporary key per start, so tokens don't survive a restart |
| `ADMIN_EMAIL` | `admin@walletledger.local` | |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_APP_USER` | `walletledger`, `walletledger`, `walletledger_app` | |
| `APP_PORT`, `POSTGRES_PORT` | `8080`, `5432` | host ports |

`.env` is git-ignored; only `.env.example`, with blank values, is committed.

## Project layout

```
src/main/java/io/github/fatahillah/walletledger/
  auth/          register, login, token issuing
  user/          users, /me, admin bootstrap
  wallet/        wallets, top-ups, admin freeze/unfreeze
  transfer/      transfers and their views
  history/       cursor-paginated transaction history
  ledger/        accounts, journals, PostingService, reconciliation
  idempotency/   Idempotency-Key handling
  common/        errors, security, JSON strictness, request ids, OpenAPI, DB role setup
src/main/resources/db/migration/   V1–V8 (Flyway)
docs/PLAN.md     plan, decisions and their reasoning
docs/demo.http   request-by-request walkthrough
docs/http-client.env.json   its variables (no secrets; the private file is git-ignored)
scripts/         demo.sh, private-key scan
```

## Limitations

- No refresh tokens or logout; access tokens simply expire after 15 minutes.
- IDR only; no fees, daily limits, withdrawals or payment gateway (top-ups come from a system
  clearing account).
- All top-ups serialize on the single clearing account; fine here, and sharding it is the next
  step at volume.
- `POST /auth/register` reveals whether an email is already registered; there is no rate limiting.
- History items carry the posting transaction's start time. A transfer that commits while a client
  is paging may appear only on the next walk from the top.
