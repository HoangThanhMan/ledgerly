# 2026-12-14-ratelimit-redis-pause: the rate limit while Redis hangs

- Date: 2026-12-14, measured runs started from 12:57 to 13:06.
- Machine: laptop, Intel Core i7-11800H (8 cores, 16 threads), 7 GB RAM, 4 GB swap, NVMe SSD (ext4), Ubuntu 26.04
  LTS, kernel 7.0.0-48-generic, on mains, governor `powersave`.
- Docker: Engine 29.7.2, Compose 5.5.0. Stack of `compose.yaml` with `perf/rate-limit/compose.yaml`, profile
  `full`, the worker scaled to 0:
  - two `api` instances of the `ledgerly-app` image (OpenJDK 25.0.5.1, `-XX:AOTCache=app.aot -Xms64m`,
    `MaxRAMPercentage=60`, `mem_limit: 512m`, no CPU limit), behind `nginx:1.29-alpine` (nginx 1.29.8);
  - `redis:8-alpine` (Redis 8.12.2, no persistence), `postgres:18-alpine` (PostgreSQL 18.7),
    `apache/kafka:4.3.1`. No observability stack.
- Code: branch `feat/redis-rate-limits`, image built from the tree of `7d6dfcd` (no change to the application,
  the Dockerfile or `compose.yaml` after it).
- Limit: one merchant on the FREE plan, its quota set to 100 requests a second with bursts of up to 100
  (`perf/rate-limit/compose.yaml`). Redis command timeout 200 ms; circuit breaker opens at 50% failures of the
  last 20 calls (at least 10), stays open 5 s, then lets 3 trial calls through.
- Load generator: k6 2.3.0 (`grafana/k6:2.3.0`, `--network host`), same machine, no CPU limit,
  `perf/k6/merchant-rate-limit.js`: `GET /v1/merchants/current` with the merchant's API key through nginx,
  `constant-arrival-rate` 300 per second. Each run: 30 s of warm-up, 170 s idle (so the warm-up leaves the
  instances' two-minute percentile window), 60 s measured.
- Run with `perf/run-rate-limit.sh 2026-12-14-ratelimit-redis-pause redis 3 1`.
- Also running: the author's desktop session (Chrome, VS Code). The containers of another project were stopped for
  the runs. Swap in use during the runs: 3903 to 4094 MB of 4,096 MB.
- Data: not reset between runs; each run's `setup()` creates its own user, merchant and API key, so every run
  starts with a full bucket.
- Store: `redis`. In each measured run Redis is frozen with `docker pause` from 10 s to 40 s (it hangs, connections
  stay open), then `docker unpause`. `pause.json` holds the two instants; `api-N-paused.json` the instances'
  metrics just before the unpause.
- The filter p99 in `api-N-paused.json` comes from each instance's percentile window, which at that moment holds the
  10 s before the pause as well; it says nothing about the few requests that waited for the timeout (see
  `report.py`, which counts them from `requests.csv.gz`).

Files of each run: `k6-summary.txt` and `summary.json` (k6; `setup_data`, which held the merchant's API key, was
removed from `summary.json` after the runs, and the keys were revoked), `k6-warmup.txt`, `requests.csv.gz` (one line per
measured request: Unix time, status, duration in ms), `api-N-before.json` and `api-N-after.json` (the limit's metrics
read from each instance's actuator before and after the run), `checks.txt` (store, pause, k6 exit code, pressure
stalls, swap) and `result.json` (`perf/rate-limit/analyze.py`). `python3 perf/rate-limit/report.py <dir>` prints
the tables.
