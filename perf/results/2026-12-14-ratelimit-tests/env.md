# 2026-12-14-ratelimit-tests: the rate limit's integration tests

`it-output.txt` holds what the rate limit's integration tests printed during one full `./gradlew build` on
2026-12-14, taken from the Gradle test reports (the reports themselves carry the machine's name and paths, so they
are not kept).

- Machine: as in `../2026-12-14-ratelimit-redis/env.md`, with the build's other tests running in the same JVM.
- Redis: `redis:8-alpine` from Testcontainers. `RedisOutageIT` starts its own container, so that pausing and killing
  it does not touch the Redis the other tests share.
- `SharedBucketIT`: two filters on one Redis (or each with its own memory store), four threads each, sending as fast
  as they can for 3 s against a quota of 50 a second with bursts of up to 50. "At most" is the burst plus what
  refills during the time measured, plus one.
- `RedisOutageIT`: quota of 5 a minute, command timeout 200 ms, circuit breaker 50% of 20 calls (at least 10), open
  for 2 s, 3 trial calls. "Redis answering" is over 200 requests, the list is the filter time of each of the 12
  requests after `docker pause` (rounded to the ms), "Circuit open" is over the 1,000 requests after them. Times
  are measured around the filter in the test's own JVM, without HTTP.
