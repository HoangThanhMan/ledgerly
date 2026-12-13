#!/usr/bin/env bash
# A short tour of the API, printed step by step: sign up, open two wallets, deposit, transfer, retry the transfer
# with the same Idempotency-Key, and read the notification the consumer wrote for the receiving wallet.
#
#   docker compose --profile full up -d --wait
#   scripts/demo.sh
#
# Every run signs up a new user, so it can run again and again. Needs curl, jq and docker compose.
# Environment: LEDGER_APP_URL (http://localhost:8080), COMPOSE_PROJECT (ledgerly).
set -euo pipefail

API=${LEDGER_APP_URL:-http://localhost:8080}
COMPOSE_PROJECT=${COMPOSE_PROJECT:-ledgerly}
cd "$(dirname "$0")/.."

TOKEN=
api() {
  local auth=()
  [ -z "$TOKEN" ] || auth=(-H "Authorization: Bearer $TOKEN")
  curl -sS --fail-with-body "${auth[@]}" "$@"
}
post() { api -X POST "$API$1" -H 'Content-Type: application/json' "${@:2}"; }
get() { api "$API$1" "${@:2}"; }
key() { cat /proc/sys/kernel/random/uuid; }
psql() { docker compose -p "$COMPOSE_PROJECT" exec -T postgres psql -U ledgerly -d "$1" -At "${@:2}"; }
vnd() { printf "%'d VND" "$1" 2>/dev/null || printf '%s VND' "$1"; }
say() { printf '\n== %s\n' "$1"; }
show() { printf '   %s\n' "$@"; }
balance() { get "/v1/wallets/$1" | jq -r .balance; }

say "Sign up and sign in"
EMAIL="demo-$(key)@example.com"
PASSWORD=demo-password-1
post /v1/auth/register -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" >/dev/null
TOKEN=$(post /v1/auth/login -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" | jq -r .accessToken)
show "user $EMAIL"

say "Open two wallets"
A=$(post /v1/wallets -d '{"currency":"VND"}' | jq -r .id)
B=$(post /v1/wallets -d '{"currency":"VND"}' | jq -r .id)
show "wallet A $A" "wallet B $B"

say "Deposit 500,000 VND into wallet A"
deposit=$(post /v1/admin/deposits -H "Idempotency-Key: $(key)" \
  -d "{\"walletId\":\"$A\",\"amount\":\"500000\",\"currency\":\"VND\"}")
show "deposit $(jq -r .status <<<"$deposit"), A holds $(vnd "$(balance "$A")")"

say "Transfer 150,000 VND from A to B"
KEY=$(key)
BODY="{\"sourceWalletId\":\"$A\",\"targetWalletId\":\"$B\",\"amount\":\"150000\",\"currency\":\"VND\"}"
transfer=$(post /v1/transfers -H "Idempotency-Key: $KEY" -d "$BODY")
show "transfer $(jq -r .id <<<"$transfer") $(jq -r .status <<<"$transfer")" \
  "A holds $(vnd "$(balance "$A")"), B holds $(vnd "$(balance "$B")")"

say "Send the same transfer again, with the same Idempotency-Key"
headers=$(mktemp)
trap 'rm -f "$headers"' EXIT
again=$(post /v1/transfers -H "Idempotency-Key: $KEY" -d "$BODY" -D "$headers")
replayed=$(tr -d '\r' <"$headers" | awk -F': ' 'tolower($1) == "idempotent-replayed" {print $2}')
show "Idempotent-Replayed: ${replayed:-absent}, same transfer id: $([ "$again" = "$transfer" ] && echo yes || echo no)" \
  "A still holds $(vnd "$(balance "$A")"), B still holds $(vnd "$(balance "$B")")"
[ "$replayed" = true ] && [ "$again" = "$transfer" ] || { echo "the retry was not replayed" >&2; exit 1; }

say "Wallet B's entries"
get "/v1/wallets/$B/entries" | jq -r '.items[] | "   \(.amount) \(.currency), balance after \(.balanceAfter)"'

say "The notification for wallet B, written by the consumer from the transfer event"
for _ in $(seq 30); do
  message=$(psql notification -c "SELECT message FROM notifications WHERE account_id = '$B'")
  [ -z "$message" ] || break
  sleep 1
done
[ -n "$message" ] || { echo "no notification for wallet B after 30 s" >&2; exit 1; }
show "$message"

printf '\nDone. Swagger UI: %s/swagger-ui.html\n' "$API"
