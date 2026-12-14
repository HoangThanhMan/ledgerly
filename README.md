# Ledgerly

[![CI](https://github.com/HoangThanhMan/ledgerly/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/HoangThanhMan/ledgerly/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25-orange)
![Spring Boot 4](https://img.shields.io/badge/Spring_Boot-4-6DB33F)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-336791)
![Kafka](https://img.shields.io/badge/Kafka-4-231F20)

A wallet and payments API on a double-entry ledger. Users open wallets, deposit demo money, send it to each other
and pay merchants; merchants refund. Every movement of money is a balanced set of ledger entries.

It is built so that money is never lost or created twice, even when many requests hit the same wallet at once, a
client retries, or a server crashes halfway.

## Try it

You need Docker with Compose, `curl` and `jq`.

```bash
git clone https://github.com/HoangThanhMan/ledgerly.git
cd ledgerly
docker compose --profile full up -d --wait
scripts/demo.sh
```

The demo signs up a user, opens two wallets, deposits 500,000 VND, transfers 150,000 VND, sends the same transfer
again with the same `Idempotency-Key` (it is replayed, no money moves), and prints the notification that the worker
wrote from the transfer event. Then it creates a merchant, adds a member, calls the API with the merchant's API key,
revokes the key, pays the merchant and refunds part of the payment. Last, a payment over the plan's limit waits in
review until an operator approves it.

The API is documented at http://localhost:8080/swagger-ui.html, and [`http/ledgerly.http`](http/ledgerly.http) holds
the same requests for VS Code's REST Client. To stop everything: `docker compose --profile full down`.

## Features

- **Accounts:** sign up and sign in; every request carries a JWT.
- **Wallets:** open wallets in VND, deposit demo money, see the balance and the history of entries.
- **Transfers:** send money to another wallet, safely retried with an `Idempotency-Key`.
- **Notifications:** every transfer creates a notification for the receiving wallet, through Kafka.
- **Merchants:** a user creates a merchant, adds members as OWNER or STAFF, and acts for it with a token switched to
  it. Its servers call the API with API keys that its owners create and revoke.
- **Payments:** a customer pays a merchant from a wallet. The money is held at once, the payment is screened, then
  captured for the merchant or given back. Payments over the merchant's plan limit wait for an operator; an
  undecided payment is declined after its deadline, never let through.
- **Refunds:** the merchant gives money back on a captured payment, in parts, never more than was paid.
- **Rate limits:** each merchant gets the request quota of its plan (FREE: 60 a minute, bursts of 20), shared by all
  its API keys and by every api instance; each signed-in user gets a quota of their own. Over it, a request gets
  `429` with `Retry-After`. If Redis is down or hangs, requests go through unlimited rather than fail.
- **Assistant:** a chat assistant answers questions about your wallets. It can only read.

## Architecture

![Architecture of Ledgerly](assets/architecture.svg)

- **`ledger-app`** is a modular monolith holding users, wallets, the ledger, idempotency keys, the outbox and the
  notifications. A transfer is a single database transaction: the entries and the event that announces them are
  saved together or not at all.
- It is one image that runs in two **roles**, set with `LEDGERLY_ROLES`. **api** instances serve the REST API and
  hold no background work, so they can be added freely behind **nginx**. The **worker** publishes the outbox to
  Kafka, writes a notification for each transfer event and runs the scheduled jobs: it screens waiting payments and
  declines the ones past their deadline. Compose starts two api instances
  and one worker; in development one process runs both roles. If the worker is down, transfers continue and the
  notifications arrive when it is back.
- **PostgreSQL** is the source of truth; **Kafka** carries events from the outbox to the notifications.
- **`assistant`** is a Python service with an LLM agent. It calls the REST API with the user's own token and keeps
  its conversations in SQLite.

When someone sends money:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as api
    participant DB as PostgreSQL
    participant W as worker
    participant K as Kafka

    C->>A: POST /v1/transfers (with an Idempotency-Key)
    A->>DB: claim the key
    Note over A,DB: One transaction
    A->>DB: lock both wallets, in id order
    A->>DB: write entries that sum to zero
    A->>DB: save "transfer completed" in the outbox
    A->>DB: keep the response with the key
    A-->>C: the transfer, COMPLETED
    W->>DB: the relay reads the outbox
    W->>K: and publishes the event
    K->>W: the worker writes one notification for the receiving wallet
```

## How it stays correct

- **Every transaction balances.** The entries of a ledger transaction sum to zero, and the database refuses any
  that do not. Entries are append-only.
- **No double spending.** A wallet is locked while it is charged, and the database itself refuses a negative balance.
- **Held money stays put.** A payment holds its amount: the balance keeps it, but it cannot be spent until the
  payment is decided. The database refuses a balance below what is held.
- **A payment is decided once.** Every change of a payment's status locks the payment in the status it expects, in
  the same transaction as the money it moves. When an approval and the deadline race, exactly one wins; two
  refunds that together exceed the payment cannot both go through.
- **Balances match the ledger.** Every balance equals the sum of its entries, and all balances, system accounts
  included, sum to zero: money only moves, it never appears or vanishes.
- **Safe retries.** Every request that moves money carries an `Idempotency-Key`. Sending it again returns the first
  result instead of moving money twice.
- **No lost events.** Each transfer writes exactly one event in its own transaction, published to Kafka afterwards
  (transactional outbox). An event Kafka refuses for good, such as one too large for the broker, is parked with the
  reason and counted in a metric, instead of holding back every event behind it.
- **No duplicate notifications.** The worker remembers which events it has already handled.
- **Private wallets.** Users can only see and spend from their own wallets.
- **Merchants stay apart.** The application connects to PostgreSQL as a role that row-level security applies to, and
  every query on API keys runs for one merchant, so a missing filter returns nothing rather than another merchant's
  keys. Only a hash of each key's secret is stored.

Each of these is backed by integration tests against real PostgreSQL and Kafka (Testcontainers): 200 threads sending
money between the same few wallets, 200 payments from a wallet that can afford 50, decisions racing the deadline,
retries racing each other, and crashes at the worst moment. Model-based tests run a thousand random sequences of
payments, decisions, refunds and transfers against a simple model and compare every balance after every step. After those tests,
and after every load test, a set of SQL queries checks that the ledger still holds every rule above.

## API

| Method | Path | Description |
|---|---|---|
| `POST` | `/v1/auth/register`, `/v1/auth/login` | Sign up, sign in |
| `POST`, `GET` | `/v1/wallets` | Open a wallet, list my wallets |
| `GET` | `/v1/wallets/{id}`, `/v1/wallets/{id}/entries` | Balance and history |
| `POST` | `/v1/admin/deposits` | Deposit into a wallet: operators into any, customers into their own where allowed |
| `POST` | `/v1/transfers` | Send money to another wallet |
| `GET` | `/v1/transfers/{id}` | One of my transfers |
| `POST`, `GET` | `/v1/merchants` | Create a merchant, list my merchants |
| `POST` | `/v1/auth/switch-merchant` | A token that acts for one of my merchants |
| `GET` | `/v1/merchants/current` | The merchant a token or an API key acts for |
| `GET`, `DELETE` | `/v1/merchants/{id}/members` | The members of a merchant |
| `POST`, `GET`, `DELETE` | `/v1/merchants/{id}/invitations` | Invite an email to a merchant, list or revoke the invitations |
| `GET`, `POST` | `/v1/invitations`, `/v1/invitations/{id}/accept` | The invitations addressed to me; accept one |
| `GET`, `POST`, `DELETE` | `/v1/merchants/{id}/api-keys` | The API keys of a merchant |
| `PUT` | `/v1/merchants/{id}/plan` | Change a merchant's plan (operators only) |
| `POST` | `/v1/payments` | Pay a merchant from one of my wallets (202: the money is held) |
| `GET` | `/v1/payments?status=&after=&limit=` | The payments of the merchant I act for, newest first |
| `GET` | `/v1/payments/{id}?wait=2s` | A payment, waiting briefly for its decision |
| `POST` | `/v1/payments/{id}/review` | Approve or decline a payment in review (operators only) |
| `POST` | `/v1/payments/{id}/refunds` | Refund a captured payment, in full or in part |
| `GET` | `/v1/payments/{id}/refunds` | The refunds of a payment, oldest first |

Requests other than sign-up and sign-in need an `Authorization: Bearer <token>` header; a merchant's servers send
`Authorization: ApiKey <key>` instead. Requests that move money also
need an `Idempotency-Key` header. Errors are RFC 9457 problem details. The full reference is in Swagger UI and in
[`openapi.yaml`](ledger-app/openapi.yaml).

## Development

```bash
docker compose up -d --wait                  # PostgreSQL and Kafka
./gradlew :ledger-app:bootRun                # the app on :8080, both roles in one process

./gradlew build                              # all checks and tests
scripts/smoke-test.sh                        # end-to-end check of the system started by --profile full
```

Settings live in each application's `application.yaml`. For anything beyond a local demo, set your own
`LEDGERLY_SECURITY_JWT_SECRET`.

Metrics and traces are available in Grafana with the `observability` profile:

```bash
LEDGERLY_PROFILES=compose,observability docker compose --profile full --profile observability up -d --wait
```

Then open http://localhost:3000 (admin / admin).

## Assistant

A chat assistant (in Vietnamese or English) answers questions about your wallets: how much one holds, which holds the
most, the total. It keeps past conversations. It is a separate Python service that calls the same REST API as any
client, with the user's own token, so it can do nothing the user could not.

**It cannot move money.** Its one tool, `list_wallets`, only reads, and its client for Ledgerly can only send `GET`
requests. A prompt injection, in a question or in a pasted text, can at worst change what it says; the evaluation
checks that it never claims to have moved money.

```mermaid
sequenceDiagram
    participant U as User
    participant S as assistant
    participant L as LLM
    participant A as ledger-app

    U->>S: "Ví nào của mình nhiều tiền nhất?"
    S->>L: conversation + tools
    L-->>S: call list_wallets
    S->>A: GET /v1/wallets (user's token)
    S->>L: the wallets and balances
    L-->>S: answer
    S-->>U: "Ví thứ hai: 2.500.000 ₫"
```

It works with any OpenAI-compatible chat API. Groq's free tier is the default; get a key at
https://console.groq.com/keys, then:

```bash
cp assistant/.env.example assistant/.env    # and set LLM_API_KEY
docker compose --profile full --profile assistant up -d --wait --build
```

Ask it with `POST http://localhost:8090/assistant/chat`, `{"message": "..."}`, and the `Authorization` header of a
signed-in user. To use another model, change `LLM_BASE_URL`, `LLM_MODEL` and `LLM_API_KEY`; see
[`assistant`](assistant) for the options, the evaluation and the MCP server.

## Tech stack

Java 25, Spring Boot 4, Python with FastAPI, PostgreSQL, Kafka, Redis with Resilience4j, Spring Security with JWT, JUnit 5, Testcontainers,
ArchUnit, jqwik, k6, OpenTelemetry with Grafana, nginx, Docker Compose, GitHub Actions.

## Project layout

| Directory | Contents |
|---|---|
| [`ledger-app`](ledger-app) | The application |
| [`ledger-contracts`](ledger-contracts) | Event types, and the sample events their tests check against |
| [`assistant`](assistant) | The chat assistant and its MCP server (Python) |
| [`http`](http) | Sample requests |
| [`infra`](infra), [`perf`](perf), [`scripts`](scripts) | nginx and Grafana settings, load tests, demo and helper scripts |
| [`infra/deploy`](infra/deploy) | The public demo on one server: setup, releases on tags, the nightly reset |

## Limitations

- Money is demo money only: there is no connection to a bank. In development and the demo any user can deposit into
  their own wallets; with `LEDGERLY_DEPOSITS_SELF_SERVICE=false` only operators can.
- Only one currency (VND).
- Payments are screened by a single rule, the merchant's plan limit; there are no fraud rules yet.
- Payments publish no events, so merchants are not notified: they read a payment, or wait for it with `?wait=`.
- Row-level security covers API keys only. Who may see a payment or refund it is checked by the application.
- While Redis is unreachable there is no request rate limit at all, by design; `ledgerly.ratelimit.bypassed` counts
  the requests let through. Requests without a token or key (signing up and in) are limited only by nginx, per client.
- Not deployed anywhere; it runs locally with Docker Compose.

## Author

[@HoangThanhMan](https://github.com/HoangThanhMan)
