#!/usr/bin/env bash
# A short tour of the API, printed step by step: sign up, open two wallets, deposit, transfer, retry the transfer
# with the same Idempotency-Key, read the notification the worker wrote for the receiving wallet, then create a
# merchant, add a member, call the API with a merchant's API key and revoke it, pay the merchant, refund part of the
# payment, and have an operator approve a payment over the plan's limit.
#
#   docker compose --profile full up -d --wait
#   scripts/demo.sh
#
# Every run signs up a new user, so it can run again and again. Needs curl, jq and docker compose.
# Environment: LEDGERLY_URL (http://localhost:8080), COMPOSE_PROJECT (ledgerly).
set -euo pipefail

API=${LEDGERLY_URL:-http://localhost:8080}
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
put() { api -X PUT "$API$1" -H 'Content-Type: application/json' "${@:2}"; }
signup() {
  local email="demo-$(key)@example.com"
  post /v1/auth/register -d "{\"email\":\"$email\",\"password\":\"$PASSWORD\"}" >/dev/null
  echo "$email"
}
login() { post /v1/auth/login -d "{\"email\":\"$1\",\"password\":\"$PASSWORD\"}" | jq -r .accessToken; }
key() { cat /proc/sys/kernel/random/uuid; }
psql() { docker compose -p "$COMPOSE_PROJECT" exec -T postgres psql -U ledgerly -d ledger -At "$@"; }
vnd() { printf "%'d VND" "$1" 2>/dev/null || printf '%s VND' "$1"; }
say() { printf '\n== %s\n' "$1"; }
show() { printf '   %s\n' "$@"; }
balance() { get "/v1/wallets/$1" | jq -r .balance; }

say "Sign up and sign in"
PASSWORD=demo-password-1
EMAIL=$(signup)
TOKEN=$(login "$EMAIL")
CUSTOMER_TOKEN=$TOKEN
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

say "The notification for wallet B, written by the worker from the transfer event"
for _ in $(seq 30); do
  message=$(psql -c "SELECT message FROM notifications WHERE account_id = '$B'")
  [ -z "$message" ] || break
  sleep 1
done
[ -n "$message" ] || { echo "no notification for wallet B after 30 s" >&2; exit 1; }
show "$message"

say "Create a merchant and act for it"
merchant=$(post /v1/merchants -d '{"name":"Demo shop"}')
M=$(jq -r .id <<<"$merchant")
show "merchant $M on plan $(jq -r .plan <<<"$merchant"), you are its $(jq -r .role <<<"$merchant")"
TOKEN=$(post /v1/auth/switch-merchant -d "{\"merchantId\":\"$M\"}" | jq -r .accessToken)
MERCHANT_TOKEN=$TOKEN

say "Invite a second user as STAFF; they accept"
STAFF=$(signup)
INVITATION=$(post "/v1/merchants/$M/invitations" -d "{\"email\":\"$STAFF\",\"role\":\"STAFF\"}" | jq -r .id)
TOKEN=$(login "$STAFF")
post "/v1/invitations/$INVITATION/accept" >/dev/null
TOKEN=$MERCHANT_TOKEN
get "/v1/merchants/$M/members" | jq -r '.items[] | "   \(.role) \(.email)"'

say "Create an API key and call the API with it"
created=$(post "/v1/merchants/$M/api-keys" -d '{"name":"demo server","scopes":["payments:read"]}')
API_KEY=$(jq -r .key <<<"$created")
show "key ldg_$(jq -r .prefix <<<"$created")_... (the secret is shown once)"
show "with the key, the current merchant is $(curl -sS --fail-with-body -H "Authorization: ApiKey $API_KEY" \
  "$API/v1/merchants/current" | jq -r .name)"

say "Revoke the key"
api -X DELETE "$API/v1/merchants/$M/api-keys/$(jq -r .id <<<"$created")"
status=$(curl -sS -o /dev/null -w '%{http_code}' -H "Authorization: ApiKey $API_KEY" "$API/v1/merchants/current")
show "the revoked key now gets HTTP $status"
[ "$status" = 401 ] || { echo "the revoked key was not refused" >&2; exit 1; }

say "Pay the merchant 120,000 VND from wallet A"
TOKEN=$CUSTOMER_TOKEN
payment=$(post /v1/payments -H "Idempotency-Key: $(key)" \
  -d "{\"merchantId\":\"$M\",\"walletId\":\"$A\",\"amount\":\"120000\",\"currency\":\"VND\",\"merchantReference\":\"order-1\"}")
P=$(jq -r .id <<<"$payment")
wallet=$(get "/v1/wallets/$A")
show "payment $P is $(jq -r .status <<<"$payment")" \
  "A holds $(vnd "$(jq -r .balance <<<"$wallet")"), of which $(vnd "$(jq -r .held <<<"$wallet")") is held"
decided=$(get "/v1/payments/$P?wait=5s")
wallet=$(get "/v1/wallets/$A")
show "a moment later the payment is $(jq -r .status <<<"$decided")" \
  "A holds $(vnd "$(jq -r .balance <<<"$wallet")"), $(vnd "$(jq -r .held <<<"$wallet")") held"
[ "$(jq -r .status <<<"$decided")" = CAPTURED ] || { echo "the payment was not captured" >&2; exit 1; }

say "The merchant refunds 20,000 VND of it"
TOKEN=$MERCHANT_TOKEN
refund=$(post "/v1/payments/$P/refunds" -H "Idempotency-Key: $(key)" -d '{"amount":"20000","currency":"VND"}')
show "refund $(jq -r .id <<<"$refund") of $(vnd "$(jq -r .amount <<<"$refund")")"
TOKEN=$CUSTOMER_TOKEN
show "the payment has $(vnd "$(get "/v1/payments/$P" | jq -r .refundedAmount)") refunded," \
  "A holds $(vnd "$(balance "$A")")"

say "A payment over the FREE plan's limit of 2,000,000 VND waits for an operator"
post /v1/admin/deposits -H "Idempotency-Key: $(key)" \
  -d "{\"walletId\":\"$A\",\"amount\":\"3000000\",\"currency\":\"VND\"}" >/dev/null
large=$(post /v1/payments -H "Idempotency-Key: $(key)" \
  -d "{\"merchantId\":\"$M\",\"walletId\":\"$A\",\"amount\":\"2500000\",\"currency\":\"VND\"}")
L=$(jq -r .id <<<"$large")
for _ in $(seq 20); do
  status=$(get "/v1/payments/$L?wait=1s" | jq -r .status)
  [ "$status" = PENDING_RISK ] || break
done
show "payment $L is $status"
[ "$status" = IN_REVIEW ] || { echo "the large payment did not go to review" >&2; exit 1; }

say "An operator approves it, then puts the merchant on the PRO plan"
OPERATOR=$(signup)
psql -c "UPDATE users SET role = 'OPS' WHERE email = '$OPERATOR'" >/dev/null
TOKEN=$(login "$OPERATOR")
show "payment $L is $(post "/v1/payments/$L/review" -d '{"decision":"APPROVE"}' | jq -r .status)"
show "merchant $M is on plan $(put "/v1/merchants/$M/plan" -d '{"plan":"PRO"}' | jq -r .plan)"

printf '\nDone. Swagger UI: %s/swagger-ui.html\n' "$API"
