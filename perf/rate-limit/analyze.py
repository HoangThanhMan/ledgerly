#!/usr/bin/env python3
"""Reduces one run of perf/run-rate-limit.sh to what the report needs.

    python3 perf/rate-limit/analyze.py raw.json.gz perf/results/<name>/run-N

Reads k6's raw output, writes requests.csv.gz (one line per request: Unix time, status, duration in milliseconds) and
result.json: requests let through (200) and refused (429) per second against the quota, client-side latency, and the
limit's own time (p99 of the filter) and counters from both api instances. If the run directory has pause.json, the
numbers are also split into before, during and after the pause of Redis.
"""

import csv
import gzip
import json
import sys
from datetime import datetime
from pathlib import Path

QUOTA_PER_SECOND = 100


def percentile(values, p):
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, min(len(ordered) - 1, int(-(-p * len(ordered) // 100)) - 1))
    return round(ordered[index], 3)


def stats(rows, start, end):
    inside = [row for row in rows if start <= row[0] < end]
    seconds = end - start
    ok = [row[2] for row in inside if row[1] == "200"]
    limited = [row[2] for row in inside if row[1] == "429"]
    other = [row for row in inside if row[1] not in ("200", "429")]
    return {
        "seconds": round(seconds, 3),
        "requests": len(inside),
        "allowed": len(ok),
        "refused": len(limited),
        "other_statuses": len(other),
        "allowed_per_second": round(len(ok) / seconds, 2) if seconds > 0 else None,
        "allowed_over_quota": round(len(ok) / seconds / QUOTA_PER_SECOND, 3) if seconds > 0 else None,
        "latency_ms": {
            "all": {"p50": percentile([r[2] for r in inside], 50), "p99": percentile([r[2] for r in inside], 99),
                    "max": percentile([r[2] for r in inside], 100)},
            "200": {"p50": percentile(ok, 50), "p99": percentile(ok, 99)},
            "429": {"p50": percentile(limited, 50), "p99": percentile(limited, 99)},
        },
    }


def measurement(path, name):
    if not path.exists():
        return None
    data = json.loads(path.read_text())
    value = data.get(name)
    if not value:
        return None
    return {m["statistic"]: m["value"] for m in value["measurements"]}


def instance(run_dir, index):
    before, after = run_dir / f"api-{index}-before.json", run_dir / f"api-{index}-after.json"
    out = {}
    for name in ("ledgerly.ratelimit.requests?tag=outcome:allowed", "ledgerly.ratelimit.requests?tag=outcome:limited",
                 "ledgerly.ratelimit.bypassed?tag=reason:timeout", "ledgerly.ratelimit.bypassed?tag=reason:error",
                 "ledgerly.ratelimit.bypassed?tag=reason:circuit_open"):
        b, a = measurement(before, name), measurement(after, name)
        out[name.split("?tag=")[1]] = None if a is None else a["COUNT"] - (b["COUNT"] if b else 0)
    percentile_after = measurement(after, "ledgerly.ratelimit.check.percentile?tag=phi:0.99")
    out["filter_p99_ms_run"] = None if percentile_after is None else round(percentile_after["VALUE"] * 1000, 3)
    paused = measurement(run_dir / f"api-{index}-paused.json", "ledgerly.ratelimit.check.percentile?tag=phi:0.99")
    if paused is not None:
        out["filter_p99_ms_until_unpause"] = round(paused["VALUE"] * 1000, 3)
    check = measurement(after, "ledgerly.ratelimit.check")
    out["filter_max_ms_recent"] = None if check is None else round(check["MAX"] * 1000, 3)
    return out


def main(raw_path, run_dir):
    run_dir = Path(run_dir)
    rows = []
    with gzip.open(raw_path, "rt", encoding="utf-8") as raw:
        for line in raw:
            point = json.loads(line)
            if point.get("type") != "Point" or point.get("metric") != "http_req_duration":
                continue
            tags = point["data"]["tags"]
            if tags.get("name") != "current":
                continue
            rows.append((datetime.fromisoformat(point["data"]["time"]).timestamp(), tags.get("status", ""),
                         point["data"]["value"]))
    rows.sort()
    with gzip.open(run_dir / "requests.csv.gz", "wt", encoding="utf-8", newline="") as out:
        writer = csv.writer(out)
        writer.writerow(["unix_seconds", "status", "duration_ms"])
        for time, status, duration in rows:
            writer.writerow([f"{time:.3f}", status, f"{duration:.3f}"])

    first, last = rows[0][0], rows[-1][0]
    result = {"run": stats(rows, first, last + 1e-6)}
    pause_file = run_dir / "pause.json"
    if pause_file.exists():
        pause = json.loads(pause_file.read_text())
        paused, unpaused = pause["paused_at"], pause["unpaused_at"]
        result["before_pause"] = stats(rows, first, paused)
        result["paused"] = stats(rows, paused, unpaused)
        # Once the circuit is open: from 2 s after the pause began.
        result["paused_after_2s"] = stats(rows, paused + 2, unpaused)
        result["after_pause"] = stats(rows, unpaused, last + 1e-6)
    result["api"] = {f"api-{i}": instance(run_dir, i) for i in (1, 2)}
    (run_dir / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(f"{len(rows)} requests, {result['run']['allowed_per_second']} allowed per second -> {run_dir}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
