#!/usr/bin/env bash
# End-to-end check of a running system, the way a client sees it: sign-up and sign-in, a deposit, a transfer, the
# retry of that transfer, the notification that the worker writes from the event, and the invariants of the ledger.
# It also checks the deployment: requests spread over both api instances, and the worker alone consumes.
#
#   docker compose --profile full up -d --wait
#   scripts/smoke-test.sh
#
# Exits with 0 only if every step passes. Needs curl, jq and docker compose.
# Environment: LEDGERLY_URL (http://localhost:8080, nginx in front of the api instances), WORKER_URL
# (http://localhost:8082), COMPOSE_PROJECT (ledgerly): the compose project of the running system.
set -euo pipefail

API=${LEDGERLY_URL:-http://localhost:8080}
WORKER=${WORKER_URL:-http://localhost:8082}
COMPOSE_PROJECT=${COMPOSE_PROJECT:-ledgerly}
cd "$(dirname "$0")/.."
STARTED=$(date -u +%Y-%m-%dT%H:%M:%SZ)

step() { printf '%-64s' "$1"; }
ok() { echo "ok${1:+ ($1)}"; }
fail() { echo "FAILED"; echo "  $1" >&2; exit 1; }
expect() { [ "$2" = "$3" ] || fail "$1: expected '$3', got '$2'"; }

compose() { docker compose -p "$COMPOSE_PROJECT" "$@"; }
psql() { compose exec -T postgres psql -U ledgerly -d ledger -At "$@"; }
# Every API call but signing up and in carries the access token, once there is one.
TOKEN=
api() {
  local auth=()
  [ -z "$TOKEN" ] || auth=(-H "Authorization: Bearer $TOKEN")
  curl -sS "${auth[@]}" "$@"
}
post() { api -X POST "$API$1" -H 'Content-Type: application/json' "${@:2}"; }
get() { api "$API$1" "${@:2}"; }
key() { cat /proc/sys/kernel/random/uuid; }

step "the api instances and the worker report UP"
expect "api health" "$(curl -sS "$API/actuator/health" | jq -r .status)" UP
expect "worker health" "$(curl -sS "$WORKER/actuator/health" | jq -r .status)" UP
ok

step "the worker serves no API"
expect "GET /v3/api-docs on the worker" "$(curl -sS -o /dev/null -w '%{http_code}' "$WORKER/v3/api-docs")" 404
ok

step "the OpenAPI document is served"
expect "operationId of POST /v1/transfers" \
  "$(curl -sS "$API/v3/api-docs" | jq -r '.paths["/v1/transfers"].post.operationId')" createTransfer
ok

step "a request without an access token is a 401 problem"
expect "problem type" "$(get /v1/wallets/$(key) | jq -r .type)" /problems/unauthenticated
ok

step "sign up and sign in"
EMAIL="smoke-$(key)@test.ledgerly.dev"
PASSWORD=smoke-test-password
user=$(post /v1/auth/register -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}")
expect "role" "$(jq -r .role <<<"$user")" CUSTOMER
TOKEN=$(post /v1/auth/login -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" | jq -r .accessToken)
[ -n "$TOKEN" ] && [ "$TOKEN" != null ] || fail "no access token"
ok

step "open two wallets and deposit 500000 into the first"
A=$(post /v1/wallets -d '{"currency":"VND"}' | jq -r .id)
B=$(post /v1/wallets -d '{"currency":"VND"}' | jq -r .id)
deposit=$(post /v1/admin/deposits -H "Idempotency-Key: $(key)" \
  -d "{\"walletId\":\"$A\",\"amount\":\"500000\",\"currency\":\"VND\"}")
expect "deposit status" "$(jq -r .status <<<"$deposit")" COMPLETED
ok

step "transfer 150000 from the first wallet to the second"
KEY=$(key)
BODY="{\"sourceWalletId\":\"$A\",\"targetWalletId\":\"$B\",\"amount\":\"150000\",\"currency\":\"VND\"}"
first=$(post /v1/transfers -H "Idempotency-Key: $KEY" -d "$BODY")
expect "transfer status" "$(jq -r .status <<<"$first")" COMPLETED
ok

step "the same request again replays the response and moves nothing"
headers=$(mktemp)
second=$(post /v1/transfers -H "Idempotency-Key: $KEY" -d "$BODY" -D "$headers")
grep -qi '^Idempotent-Replayed: true' "$headers" || fail "the retry has no Idempotent-Replayed: true header"
rm -f "$headers"
expect "replayed body" "$second" "$first"
expect "balance of the first wallet" "$(get /v1/wallets/$A | jq -r .balance)" 350000
expect "balance of the second wallet" "$(get /v1/wallets/$B | jq -r .balance)" 150000
ok

step "a transfer the wallet cannot afford is a 422 problem"
problem=$(post /v1/transfers -H "Idempotency-Key: $(key)" \
  -d "{\"sourceWalletId\":\"$B\",\"targetWalletId\":\"$A\",\"amount\":\"150001\",\"currency\":\"VND\"}")
expect "problem type" "$(jq -r .type <<<"$problem")" /problems/insufficient-funds
ok

step "the worker writes one notification for the second wallet"
# Usually within a second. After a worker was killed, the broker first waits for its session to time out
# (45 s by default) before the partitions go to the running worker.
waited=0
until [ "$(psql -c "SELECT count(*) FROM notifications WHERE account_id = '$B'")" = 1 ]; do
  [ "$waited" -lt 90 ] || fail "no notification for wallet $B after 90 s"
  sleep 1
  waited=$((waited + 1))
done
ok "after $waited s"

step "ledger and event invariants hold"
for script in scripts/invariants.sql scripts/invariants-events.sql; do
  violations=$(psql <"$script")
  [ -z "$violations" ] || fail "$script lists violations: $violations"
done
ok

step "nginx spread the requests over both api instances"
# The addresses of the instances that answered this run's requests.
instances=$(compose logs --no-color --since "$STARTED" nginx | grep -oE 'upstream=[0-9.]+:[0-9]+' | sort -u | wc -l)
[ "$instances" -ge 2 ] || fail "nginx sent every request to the same instance"
ok "$instances instances"

step "the worker is the one member of the consumer group"
members=$(compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --describe --group notification-consumer --members 2>/dev/null | awk '$1 == "notification-consumer"' | wc -l)
expect "members of notification-consumer" "$members" 1
ok

echo "Smoke test passed."
