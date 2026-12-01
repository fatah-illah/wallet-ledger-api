#!/usr/bin/env bash
# End-to-end walkthrough of the API against a running instance (docker compose up).
#
#   register -> wallets -> top-up -> transfer -> retry with the same Idempotency-Key
#   -> history (paged) -> recipient's view, ownership 404, rejected requests
#   -> admin: reconciliation, freeze and unfreeze
#
# Every step checks the HTTP status (and key fields); the script stops at the first surprise and
# prints the response. It is safe to run repeatedly: each run registers new, unique users.
#
# Needs only bash and curl. Settings (environment variables):
#   BASE_URL        default http://localhost:${APP_PORT:-8080}
#   ADMIN_EMAIL     default from .env, else admin@walletledger.local
#   ADMIN_PASSWORD  default from .env; if unset, the admin step is skipped
set -euo pipefail

cd "$(dirname "$0")/.."

env_value() { # read KEY=value from .env without executing it
  [[ -f .env ]] && grep -E "^$1=" .env | tail -n 1 | cut -d= -f2- || true
}

APP_PORT="${APP_PORT:-$(env_value APP_PORT)}"
BASE_URL="${BASE_URL:-http://localhost:${APP_PORT:-8080}}"
ADMIN_EMAIL="${ADMIN_EMAIL:-$(env_value ADMIN_EMAIL)}"
ADMIN_EMAIL="${ADMIN_EMAIL:-admin@walletledger.local}"
ADMIN_PASSWORD="${ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"

API="$BASE_URL/api/v1"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
CHECKS=0

# ---- helpers ------------------------------------------------------------------------------------

new_key() { # an Idempotency-Key (a UUID when possible)
  if command -v uuidgen >/dev/null; then uuidgen | tr 'A-Z' 'a-z'
  elif [[ -r /proc/sys/kernel/random/uuid ]]; then cat /proc/sys/kernel/random/uuid
  else printf 'demo-%s-%s-%s' "$(date +%s)" "$RANDOM" "$RANDOM"
  fi
}

# call METHOD PATH [BODY] [TOKEN] [IDEMPOTENCY_KEY] -> sets STATUS, BODY, HEADERS
call() {
  local method=$1 path=$2 body=${3:-} token=${4:-} key=${5:-}
  local args=(-s -X "$method" -D "$WORK/headers" -o "$WORK/body" -w '%{http_code}')
  [[ -n $token ]] && args+=(-H "Authorization: Bearer $token")
  [[ -n $key ]] && args+=(-H "Idempotency-Key: $key")
  [[ -n $body ]] && args+=(-H 'Content-Type: application/json' --data "$body")
  STATUS=$(curl "${args[@]}" "$API$path")
  BODY=$(cat "$WORK/body")
  HEADERS=$(tr -d '\r' <"$WORK/headers")
}

# field NAME: the value of the first "NAME":"text" or "NAME":number in BODY (compact JSON)
field() {
  { printf '%s' "$BODY" | grep -oE "\"$1\":(\"[^\"]*\"|-?[0-9]+)" || true; } \
    | head -n 1 | sed -E "s/^\"$1\":\"?([^\"]*)\"?$/\1/"
}

fail() {
  printf '\n  FAILED: %s\n  HTTP %s\n  %s\n' "$1" "$STATUS" "$BODY" >&2
  exit 1
}

expect() { # expect STATUS "description"
  [[ $STATUS == "$1" ]] || fail "$2 (expected HTTP $1)"
  CHECKS=$((CHECKS + 1))
  printf '  ok  %-62s HTTP %s\n' "$2" "$STATUS"
}

expect_equal() { # expect_equal ACTUAL EXPECTED "description"
  [[ $1 == "$2" ]] || fail "$3: expected '$2', got '$1'"
  CHECKS=$((CHECKS + 1))
  printf '  ok  %s\n' "$3"
}

step() { printf '\n%s\n' "$1"; }

# ---- 0. wait for the app ------------------------------------------------------------------------

printf 'Demo against %s\n' "$BASE_URL"
for _ in $(seq 1 60); do
  curl -sf "$BASE_URL/actuator/health/readiness" >/dev/null && break
  sleep 1
done
curl -sf "$BASE_URL/actuator/health/readiness" >/dev/null \
  || { echo "The app is not ready at $BASE_URL (start it with: docker compose up --build -d --wait)" >&2; exit 1; }

RUN="$(date +%s)$RANDOM"
PASSWORD='demo-password-123'

# ---- 1. users -----------------------------------------------------------------------------------

step "1. Register Alice and Bob"
call POST /auth/register "{\"email\":\"alice.$RUN@example.com\",\"password\":\"$PASSWORD\",\"fullName\":\"Alice\"}"
expect 201 "register Alice"
ALICE=$(field accessToken)
call POST /auth/register "{\"email\":\"bob.$RUN@example.com\",\"password\":\"$PASSWORD\",\"fullName\":\"Bob\"}"
expect 201 "register Bob"
BOB=$(field accessToken)
call GET /me "" "$ALICE"
expect 200 "GET /me with Alice's token"
expect_equal "$(field email)" "alice.$RUN@example.com" "/me returns Alice"
call GET /me
expect 401 "GET /me without a token"

# ---- 2. wallets ---------------------------------------------------------------------------------

step "2. Open a wallet each"
call POST /wallets "" "$ALICE"
expect 201 "Alice opens a wallet"
ALICE_WALLET=$(field id)
ALICE_NUMBER=$(field walletNumber)
call POST /wallets "" "$BOB"
expect 201 "Bob opens a wallet"
BOB_WALLET=$(field id)
BOB_NUMBER=$(field walletNumber)
printf '      Alice: wallet %s   Bob: wallet %s\n' "$ALICE_NUMBER" "$BOB_NUMBER"

# ---- 3. top-up ----------------------------------------------------------------------------------

step "3. Alice tops up 100,000 IDR"
call POST "/wallets/$ALICE_WALLET/top-ups" '{"amount":100000}' "$ALICE" "$(new_key)"
expect 201 "top-up"
expect_equal "$(field balance)" "100000" "Alice's balance is 100000"
call POST "/wallets/$ALICE_WALLET/top-ups" '{"amount":100000}' "$ALICE"
expect 400 "top-up without an Idempotency-Key is rejected"

# ---- 4. transfer + retry ------------------------------------------------------------------------

step "4. Alice sends Bob 25,000 IDR, then retries with the same Idempotency-Key"
KEY=$(new_key)
TRANSFER="{\"fromWalletId\":\"$ALICE_WALLET\",\"toWalletNumber\":\"$BOB_NUMBER\",\"amount\":25000,\"note\":\"Lunch\"}"
call POST /transfers "$TRANSFER" "$ALICE" "$KEY"
expect 201 "transfer"
TRANSFER_ID=$(field id)
call POST /transfers "$TRANSFER" "$ALICE" "$KEY"
expect 201 "same request, same key: replayed, not sent twice"
expect_equal "$(field id)" "$TRANSFER_ID" "the replay returns the same transfer id"
grep -qi '^Idempotent-Replayed: true' <<<"$HEADERS" || fail "missing Idempotent-Replayed header"
call GET "/wallets/$ALICE_WALLET" "" "$ALICE"
expect_equal "$(field balance)" "75000" "Alice was debited once: 75000"
call GET "/wallets/$BOB_WALLET" "" "$BOB"
expect_equal "$(field balance)" "25000" "Bob was credited once: 25000"

step "5. Requests the API refuses"
call POST /transfers "${TRANSFER/25000/30000}" "$ALICE" "$KEY"
expect 422 "same key, different amount (IDEMPOTENCY_KEY_REUSED)"
expect_equal "$(field code)" "IDEMPOTENCY_KEY_REUSED" "error code"
call POST /transfers "{\"fromWalletId\":\"$ALICE_WALLET\",\"toWalletNumber\":\"$BOB_NUMBER\",\"amount\":1000000}" "$ALICE" "$(new_key)"
expect 422 "more than the balance (INSUFFICIENT_FUNDS)"
expect_equal "$(field code)" "INSUFFICIENT_FUNDS" "error code"
call POST /transfers "{\"fromWalletId\":\"$ALICE_WALLET\",\"toWalletNumber\":\"$BOB_NUMBER\",\"amount\":100.5}" "$ALICE" "$(new_key)"
expect 400 "a decimal amount"
expect_equal "$(field detail)" "Field 'amount' must be a whole number" "error detail names the field"

# ---- 6. who can see what ------------------------------------------------------------------------

step "6. Visibility and ownership"
call GET "/transfers/$TRANSFER_ID" "" "$BOB"
expect 200 "Bob sees the transfer he received"
expect_equal "$(field direction)" "INCOMING" "Bob's view is INCOMING"
expect_equal "$(field fromWalletNumber)" "$ALICE_NUMBER" "Bob sees Alice's wallet number"
[[ $BODY != *"$ALICE_WALLET"* ]] || fail "Bob's view leaks Alice's wallet id"
call GET "/wallets/$ALICE_WALLET" "" "$BOB"
expect 404 "Bob cannot see Alice's wallet (404, not 403)"
call POST "/wallets/$ALICE_WALLET/top-ups" '{"amount":1}' "$BOB" "$(new_key)"
expect 404 "Bob cannot top up Alice's wallet"

# ---- 7. history ---------------------------------------------------------------------------------

step "7. Alice's history, one item per page"
call GET "/wallets/$ALICE_WALLET/transactions?limit=1" "" "$ALICE"
expect 200 "page 1"
expect_equal "$(field type)" "TRANSFER_OUT" "newest first: the transfer (-25000)"
CURSOR=$(field nextCursor)
[[ -n $CURSOR ]] || fail "page 1 should have a nextCursor"
call GET "/wallets/$ALICE_WALLET/transactions?limit=1&cursor=$CURSOR" "" "$ALICE"
expect 200 "page 2 (cursor from page 1)"
expect_equal "$(field type)" "TOPUP" "then the top-up (+100000)"
[[ $BODY == *'"nextCursor":null'* ]] || fail "page 2 should be the last page"
CHECKS=$((CHECKS + 1))
printf '  ok  last page has no nextCursor\n'

# ---- 8. admin -----------------------------------------------------------------------------------

step "8. Admin: reconcile the ledger, freeze and unfreeze a wallet"
if [[ -z $ADMIN_PASSWORD ]]; then
  printf '  --  skipped: set ADMIN_PASSWORD (or put it in .env) to run this step\n'
else
  call POST /auth/login "{\"email\":\"$ADMIN_EMAIL\",\"password\":\"$ADMIN_PASSWORD\"}"
  expect 200 "admin login"
  ADMIN=$(field accessToken)
  call GET /admin/reconciliation "" "$ALICE"
  expect 403 "a regular user is forbidden"
  call GET /admin/reconciliation "" "$ADMIN"
  expect 200 "reconciliation"
  [[ $BODY == *'"balanced":true'* ]] || fail "the ledger does not reconcile"
  CHECKS=$((CHECKS + 1))
  printf '  ok  every balance equals its entries; everything sums to 0\n'

  call POST "/admin/wallets/$BOB_WALLET/freeze" '{"reason":"Demo: suspicious activity"}' "$ADMIN"
  expect 200 "admin freezes Bob's wallet"
  call POST /transfers "{\"fromWalletId\":\"$ALICE_WALLET\",\"toWalletNumber\":\"$BOB_NUMBER\",\"amount\":1000}" "$ALICE" "$(new_key)"
  expect 422 "a transfer to a frozen wallet is refused"
  expect_equal "$(field code)" "WALLET_FROZEN" "error code"
  call POST "/admin/wallets/$BOB_WALLET/unfreeze" '{"reason":"Demo: cleared after review"}' "$ADMIN"
  expect 200 "admin unfreezes it"
fi

printf '\nAll %d checks passed.\n' "$CHECKS"
