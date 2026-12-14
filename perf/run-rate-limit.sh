#!/usr/bin/env bash
# Does the rate limit hold when two api instances share the load? Runs the merchant scenario several
# times against the stack of compose.yaml with perf/rate-limit/compose.yaml, and stores for each run the k6 summary, one
# line per request, the limit's metrics of both api instances and the machine's pressure.
#
#   perf/run-rate-limit.sh <results-name> <redis|memory> [runs] [pause]
#
# pause=1 pauses Redis (docker pause: it hangs, it does not die) from 10 s to 40 s into each 60 s run.
#
# Expects the images to be built (docker compose --profile full build) and nothing else of Ledgerly running. Starts
# the stack itself, without the worker, which plays no part here. Environment: RATE (300), K6_IMAGE
# (grafana/k6:2.3.0), WORK (build/k6-raw), IDLE (170, seconds between warm-up and measurement: longer than the
# two minutes the instances' percentile window holds, so the warm-up is not in it).
set -u

NAME=${1:?usage: perf/run-rate-limit.sh <results-name> <redis|memory> [runs] [pause]}
STORE=${2:?usage: perf/run-rate-limit.sh <results-name> <redis|memory> [runs] [pause]}
RUNS=${3:-3}
PAUSE=${4:-0}
RATE=${RATE:-300}
K6_IMAGE=${K6_IMAGE:-grafana/k6:2.3.0}
WORK=${WORK:-build/k6-raw}
IDLE=${IDLE:-170}
OUT=perf/results/$NAME
COMPOSE=(docker compose -p ledgerly -f compose.yaml -f perf/rate-limit/compose.yaml --profile full)

mkdir -p "$OUT" "$WORK"
WORK=$(cd "$WORK" && pwd)
# shellcheck source=perf/lib.sh
. perf/lib.sh

RATELIMIT_STORE=$STORE "${COMPOSE[@]}" up -d --wait --no-build --scale worker=0 >/dev/null 2>&1 \
  || { echo "the stack did not start" >&2; exit 1; }
redis_id=$("${COMPOSE[@]}" ps -q redis)

# The limit's metrics of api instance $1, as one JSON object.
instance_metrics() {
  local index=$1 first=1
  get() { "${COMPOSE[@]}" exec -T --index "$index" api wget -q -O - "http://localhost:8080/actuator/metrics/$1" 2>/dev/null; }
  echo "{"
  for metric in \
    "ledgerly.ratelimit.check.percentile?tag=phi:0.99" \
    "ledgerly.ratelimit.check" \
    "ledgerly.ratelimit.requests?tag=outcome:allowed" \
    "ledgerly.ratelimit.requests?tag=outcome:limited" \
    "ledgerly.ratelimit.bypassed?tag=reason:timeout" \
    "ledgerly.ratelimit.bypassed?tag=reason:error" \
    "ledgerly.ratelimit.bypassed?tag=reason:circuit_open" \
    "ledgerly.ratelimit.circuit.state"; do
    [ $first = 1 ] || echo ","
    first=0
    printf '  "%s": %s\n' "$metric" "$(get "$metric" || echo null)"
  done
  echo "}"
}

# k6_run <duration> <run id> [k6 options]
k6_run() {
  docker run --rm --network host --user "$(id -u):$(id -g)" -v "$PWD/perf:/perf:ro" -v "$WORK:/out" \
    -e RATE="$RATE" -e WARMUP=0s -e DURATION="$1" -e RUN_ID="$2" \
    "$K6_IMAGE" run --no-usage-report --quiet "${@:3}" /perf/k6/merchant-rate-limit.js
}

for run in $(seq 1 "$RUNS"); do
  R=$OUT/run-$run
  mkdir -p "$R"
  echo "$(date +%T) run $run: warm-up"
  k6_run 30s "$(date +%s)-w$run" > "$R/k6-warmup.txt" 2>&1
  sleep "$IDLE"

  for i in 1 2; do instance_metrics "$i" > "$R/api-$i-before.json"; done
  memory_before=$(stall_us memory); cpu_before=$(stall_us cpu); io_before=$(stall_us io)
  swap_before=$(swap_used_mb)
  rm -f "$WORK/raw-$run.json.gz" "$WORK/summary-$run.json"
  echo "$(date +%T) run $run: measuring, store $STORE, pause $PAUSE"
  start=$(date +%s.%N)
  k6_run 60s "$(date +%s)-m$run" --summary-export "/out/summary-$run.json" --out "json=/out/raw-$run.json.gz" \
    > "$R/k6-summary.txt" 2>&1 &
  k6_pid=$!
  if [ "$PAUSE" = 1 ]; then
    sleep 10
    docker pause "$redis_id" >/dev/null && paused_at=$(date +%s.%N)
    sleep 30
    # The window of the percentile now holds the 10 s before the pause and the 30 s of it.
    for i in 1 2; do instance_metrics "$i" > "$R/api-$i-paused.json"; done
    docker unpause "$redis_id" >/dev/null && unpaused_at=$(date +%s.%N)
    printf '{"paused_at": %s, "unpaused_at": %s}\n' "$paused_at" "$unpaused_at" > "$R/pause.json"
  fi
  wait "$k6_pid"
  k6_exit=$?
  for i in 1 2; do instance_metrics "$i" > "$R/api-$i-after.json"; done
  # The summary carries setup()'s return value, the merchant's API key among it: leave that out.
  python3 -I -c 'import json, sys; s = json.load(open(sys.argv[1])); s.pop("setup_data", None)
json.dump(s, open(sys.argv[2], "w"), indent=4)' "$WORK/summary-$run.json" "$R/summary.json" 2>/dev/null \
    || echo "k6 wrote no summary, exit $k6_exit" >&2
  {
    echo "store: $STORE"
    echo "redis paused from 10 s to 40 s: $([ "$PAUSE" = 1 ] && echo yes || echo no)"
    echo "k6 exit code: $k6_exit"
    echo "started: $start"
    echo "memory stall during k6: $(( ($(stall_us memory) - memory_before) / 1000 )) ms"
    echo "cpu stall during k6: $(( ($(stall_us cpu) - cpu_before) / 1000 )) ms"
    echo "io stall during k6: $(( ($(stall_us io) - io_before) / 1000 )) ms"
    echo "swap used before and after: $swap_before MB, $(swap_used_mb) MB"
  } > "$R/checks.txt"
  python3 -I perf/rate-limit/analyze.py "$WORK/raw-$run.json.gz" "$R"
  rm -f "$WORK/raw-$run.json.gz" "$WORK/summary-$run.json"
  echo "$(date +%T) run $run done, k6 exit code $k6_exit"
done
