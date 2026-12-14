# Changelog

All notable changes to this project are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

Ledgerly is a wallet API again: the event ticketing that grew on top of the wallet after 1.0.0 is gone.

### Added

- A chat assistant that answers questions about the user's wallets. It only reads, with the user's own token, and
  keeps its conversations in SQLite; its tool is also available as an MCP server
- Sample requests in `http/ledgerly.http` and a demo script, `scripts/demo.sh`
- `GET /` redirects to Swagger UI
- Roles for an instance, set with `LEDGERLY_ROLES`: `api` serves the REST API, `worker` relays the outbox, writes the
  notifications and runs the scheduled jobs; both by default. An unknown role stops the instance at startup
- Compose runs two api instances behind nginx and one worker
- Merchants: a user creates one and becomes its `OWNER`, invites others by email as `OWNER` or `STAFF`, and acts for
  it with a token from `POST /v1/auth/switch-merchant`. Each merchant has a payout account in the ledger and a plan,
  `FREE` or `PRO`, that only an operator changes
- API keys of a merchant, created and revoked by its owners, sent as `Authorization: ApiKey <key>`. Only a hash of
  the secret is stored, and the key is shown once
- Row-level security on API keys: the application connects as the role `ledgerly_app`, and Flyway as the owner
- Holds: money set aside in a wallet for a payment. Wallets show `held` and `available` besides `balance`, and every
  debit, transfers included, may spend only what is available
- Payments: `POST /v1/payments` holds the amount and answers 202; the worker approves payments up to the merchant's
  plan limit and sends larger ones to review; `POST /v1/payments/{id}/review` lets an operator decide; payments not
  decided in time are declined (`risk-timeout`, `review-expired`). `GET /v1/payments/{id}?wait=2s` waits briefly
  for the decision. API keys with `payments:read` may read the merchant's payments
- Refunds: `POST /v1/payments/{id}/refunds` gives money back from the merchant's clearing account, in parts, up to the
  amount paid, for the merchant's members, its API keys with `payments:write` and operators
- A public demo on one server: `compose.prod.yaml` runs the images from the registry behind a Cloudflare tunnel, with
  limits per visitor in nginx; a release tag builds the image, deploys it and checks it through the public URL; the
  data is dumped and reset every night (`infra/deploy`). A tag deploys only a commit of `main` that CI passed
- The outbox relay parks an event Kafka refuses for good, such as one larger than the broker accepts, with the
  reason, and goes on with the events behind it; `ledgerly.outbox.parked` counts the parked events
- `GET /v1/payments` lists the payments of the merchant the caller acts for, newest first, page by page, optionally
  in one status; `GET /v1/payments/{id}/refunds` lists the refunds of a payment to whoever may read it
- Request rate limits in the api role: a token bucket in Redis per merchant (for requests with its API keys, all keys
  sharing the plan's quota) and per user (for requests with an access token), so every api instance draws from the
  same bucket. Over the quota a request gets `429 rate-limited` with `Retry-After`, and limited responses carry
  `RateLimit-Limit`, `RateLimit-Remaining` and `RateLimit-Reset`. A refused request does not use up its
  `Idempotency-Key`. Quotas are set per plan in `ledgerly.ratelimit`. If Redis fails or hangs, requests go through
  unlimited after at most 200 ms, and once a circuit breaker opens without asking Redis at all;
  `ledgerly.ratelimit.bypassed` counts them. Redis is not part of the health check. Compose runs Redis, with a
  password on the server
- The worker deletes outbox events published more than 7 days ago and forgets handled events after 14 days, longer
  than Kafka keeps them, so neither table grows forever. Notifications are kept

### Changed

- Every user has one role, `CUSTOMER` or `OPS` (an operator)
- A deposit can only go into one of the caller's own wallets, unless the caller is an operator, who may deposit
  into any wallet. With `ledgerly.deposits.self-service=false` only operators may deposit
- Notifications are a module of `ledger-app`, run by the worker, and their tables are in the `ledger` database
- The application logs in to PostgreSQL as `ledgerly_app`, with a password of its own
  (`SPRING_DATASOURCE_PASSWORD`), instead of logging in as the owner and switching role: a session could switch
  back with `RESET ROLE` and bypass row-level security. Flyway still runs as the owner
- Signing up answers 202 without a body whether or not the email was registered before, so the API no longer tells
  which emails are registered; `email-taken` is gone
- Members join a merchant by invitation: an owner invites an email (`POST /v1/merchants/{id}/invitations`) with the
  same answer whether or not it is registered, and the user who signs in with it accepts within 7 days
  (`POST /v1/invitations/{id}/accept`). Adding a registered user directly, and `unknown-user`, are gone: they told
  which emails are registered
- Screening reads the plans of a batch's merchants in one query, and the payment jobs pass over a payment another
  worker or an operator holds instead of waiting for it
- Deciding or refunding a payment waits at most `ledgerly.payments.lock-timeout` (2 s) for the payment's row, then
  answers 503 with `Retry-After`, as postings already did for accounts

### Removed

- Event ticketing: events, ticket classes, orders and their tables, and the organizer role
- The web pages and the live ticket counts over WebSocket (STOMP)
- Redis, which served only the event cache and the order rate limit
- The separate `notification-consumer` service and its `notification` database

## [1.0.0] - 2026-10-19

The first release: wallets, deposits and transfers on a double-entry ledger, safe under concurrency and retries, with events delivered through an outbox to an idempotent consumer.

### Added

**Ledger**

- Core ledger schema with invariants enforced by the database: append-only entries, entries of a transaction that sum to zero, no negative wallet balance
- `Money` in minor units and the posting rules, as plain Java
- JDBC repositories and the ledger service
- Account rows are locked in `id` order before a posting, with a lock timeout that answers `503`

**Wallet API**

- Open a wallet, read its balance and entry history, transfer, deposit, with RFC 9457 Problem Details for errors
- Transfers and deposits are idempotent per `Idempotency-Key`
- An OpenAPI document that describes every operation, parameter and problem, served with Swagger UI and kept as `ledger-app/openapi.yaml`

**Idempotency**

- `idempotency_keys` table and repository
- An action runs at most once per key, in two phases with a lease and a fencing token
- Expired keys are deleted in batches on a schedule

**Events**

- Event envelope, `TransferCompleted` and topic names shared by producer and consumer
- A `TransferCompleted` event is written in the transfer's own transaction
- A relay publishes outbox events to Kafka at least once
- `notification-consumer` handles each event id once

**Observability**

- Traces and metrics exported over OTLP, with the trace carried through the outbox to the consumer
- A counter of transfers by outcome, incremented once the transaction has committed
- A compose profile with Grafana and a provisioned dashboard

**Packaging**

- Container images for the applications (layered jar, Java 25 AOT cache, unprivileged user) and a compose profile that runs the whole system with one command

### Fixed

- The image could not start in a container of 512 MB once its startup cache held more than about 5.6 MB of objects:
  the initial heap was too small to load them. It now starts with a 64 MB heap
- A deposit or transfer that would overflow a 64-bit balance is rejected with `422 balance-limit-exceeded` instead of answering `500`
- A failed send to Kafka no longer writes the record, with its wallets and amounts, to the log

### Tests and quality

- Build conventions: Spotless, Error Prone, NullAway and JaCoCo
- Integration tests in their own suite, on real PostgreSQL and Kafka through shared Testcontainers
- ArchUnit rules for the module boundaries
- Invariant queries and a checker that runs them after concurrency tests
- Model-based property test with jqwik
- The build fails when coverage of the domain packages drops below 80%
- Concurrent retries and recovery after a crash, for idempotency
- A k6 constant-arrival-rate scenario and a driver that checks the ledger after every run
- An end-to-end smoke test of the containerised system, run in CI
- CI with a coverage summary and weekly dependency updates

[Unreleased]: https://github.com/HoangThanhMan/ledgerly/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/HoangThanhMan/ledgerly/releases/tag/v1.0.0
