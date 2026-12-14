#!/usr/bin/env python3
"""Prints the runs of perf/run-rate-limit.sh as Markdown tables, from their result.json files.

    python3 perf/rate-limit/report.py perf/results/<name> [perf/results/<name> ...]
"""

import gzip
import json
import sys
from pathlib import Path


def fmt(value, digits=2):
    if value is None:
        return "–"
    if isinstance(value, float):
        return f"{value:.{digits}f}"
    return str(value)


def api_sum(result, key):
    values = [api.get(key) for api in result["api"].values()]
    return None if any(v is None for v in values) else sum(values)


def main(directories):
    print("| Run | Store | Sent/s | Let through/s | Over quota | 429 | Other | p99 200 (ms) | p99 429 (ms) |"
          " Filter p99 api-1 / api-2 (ms) | Bypassed |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    pauses = []
    for directory in map(Path, directories):
        for run in sorted(directory.glob("run-*")):
            result = json.loads((run / "result.json").read_text())
            whole = result["run"]
            bypassed = sum(api_sum(result, k) or 0 for k in ("reason:timeout", "reason:error", "reason:circuit_open"))
            store = next(line.split(": ", 1)[1] for line in (run / "checks.txt").read_text().splitlines()
                         if line.startswith("store: "))
            print(f"| {directory.name}/{run.name} | {store} "
                  f"| {fmt(whole['requests'] / whole['seconds'], 1)} | {fmt(whole['allowed_per_second'], 1)} "
                  f"| {fmt(whole['allowed_over_quota'], 3)} | {whole['refused']} | {whole['other_statuses']} "
                  f"| {fmt(whole['latency_ms']['200']['p99'])} | {fmt(whole['latency_ms']['429']['p99'])} "
                  f"| {fmt(result['api']['api-1']['filter_p99_ms_run'], 3)} / "
                  f"{fmt(result['api']['api-2']['filter_p99_ms_run'], 3)} | {bypassed:.0f} |")
            if "paused" in result:
                pauses.append((f"{directory.name}/{run.name}", result, run))
    if not pauses:
        return
    print()
    print("| Run | Phase | Seconds | Let through/s | 429 | p50 all (ms) | p99 all (ms) | max all (ms) |")
    print("|---|---|---|---|---|---|---|---|")
    for name, result, _ in pauses:
        for phase in ("before_pause", "paused", "paused_after_2s", "after_pause"):
            p = result[phase]
            print(f"| {name} | {phase} | {fmt(p['seconds'], 1)} | {fmt(p['allowed_per_second'], 1)} | {p['refused']} "
                  f"| {fmt(p['latency_ms']['all']['p50'])} | {fmt(p['latency_ms']['all']['p99'])} "
                  f"| {fmt(p['latency_ms']['all']['max'])} |")
    print()
    print("| Run | api | Filter p99 until unpause (ms) | timeout | error | circuit_open |")
    print("|---|---|---|---|---|---|")
    for name, result, _ in pauses:
        for api, values in result["api"].items():
            print(f"| {name} | {api} | {fmt(values.get('filter_p99_ms_until_unpause'), 3)} "
                  f"| {fmt(values['reason:timeout'], 0)} | {fmt(values['reason:error'], 0)} "
                  f"| {fmt(values['reason:circuit_open'], 0)} |")
    print()
    print("Requests that took 100 ms or more while Redis was paused, by second since the pause:")
    print()
    print("| Run | All | In the first 2 s | Later, at second |")
    print("|---|---|---|---|")
    for name, _, run in pauses:
        print(f"| {name} | {slow_requests(run)} |")


def slow_requests(run):
    """Counts the requests of 100 ms or more after the pause, from requests.csv.gz and pause.json."""
    paused_at = json.loads((run / "pause.json").read_text())["paused_at"]
    with gzip.open(run / "requests.csv.gz", "rt") as lines:
        next(lines)
        slow = [float(t) - paused_at for t, _, ms in (line.strip().split(",") for line in lines) if float(ms) >= 100]
    later = sorted({round(second) for second in slow if second >= 2})
    return f"{len(slow)} | {sum(1 for second in slow if second < 2)} | {', '.join(map(str, later))}"


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    main(sys.argv[1:])
