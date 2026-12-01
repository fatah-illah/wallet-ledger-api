#!/usr/bin/env bash
# Dev container / Codespaces: create .env from .env.example on first create, if it is missing.
#
# Same generation as the CI e2e job: random passwords from `openssl rand` and a fresh 2048-bit RSA
# key as PKCS#8 DER/base64 (one line, no PEM header). Each codespace gets its own values. This runs
# as postCreateCommand, not onCreateCommand, so it never ends up in a shared prebuild snapshot.
# .env is git-ignored and readable only by its owner. No value is printed.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -f .env ]]; then
  echo ".env already exists; leaving it unchanged."
  exit 0
fi

postgres_password="$(openssl rand -hex 24)"
app_password="$(openssl rand -hex 24)"
admin_password="$(openssl rand -hex 16)"
# pkcs8 -topk8: OpenSSL 3's "genpkey -outform DER" writes PKCS#1, the app needs PKCS#8.
jwt_key="$(openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:2048 \
  | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 -w0)"

umask 077
# Fill the blank values in a copy of .env.example; its comments and optional settings stay.
# "|" is a safe sed delimiter: hex and base64 never contain it.
sed -e "s|^POSTGRES_PASSWORD=$|POSTGRES_PASSWORD=${postgres_password}|" \
    -e "s|^POSTGRES_APP_PASSWORD=$|POSTGRES_APP_PASSWORD=${app_password}|" \
    -e "s|^ADMIN_PASSWORD=$|ADMIN_PASSWORD=${admin_password}|" \
    -e "s|^JWT_PRIVATE_KEY=$|JWT_PRIVATE_KEY=${jwt_key}|" \
    .env.example > .env

for name in POSTGRES_PASSWORD POSTGRES_APP_PASSWORD ADMIN_PASSWORD JWT_PRIVATE_KEY; do
  grep -qE "^${name}=.+" .env || { echo "create-env: ${name} was not set in .env" >&2; exit 1; }
done
echo "Created .env with fresh random passwords and JWT key (git-ignored)."
echo "Admin login: admin@walletledger.local / the ADMIN_PASSWORD shown by: grep ADMIN_PASSWORD .env"
