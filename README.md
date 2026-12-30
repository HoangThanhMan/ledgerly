# Ledgerly

[![CI](https://github.com/HoangThanhMan/ledgerly/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/HoangThanhMan/ledgerly/actions/workflows/ci.yml)
![Java 25](https://img.shields.io/badge/Java-25-orange)
![Spring Boot 4](https://img.shields.io/badge/Spring_Boot-4-6DB33F)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-336791)
![Kafka](https://img.shields.io/badge/Kafka-4-231F20)
![Redis](https://img.shields.io/badge/Redis-8-DC382D)

A digital wallet and payment system that never loses money or creates it twice.

People open wallets, send money to each other and pay shops, and shops can refund them. The hard part of such a system
is staying correct when things go wrong: two payments at the same moment, a request sent twice because the network
dropped, or a server that crashes halfway. Ledgerly is built around exactly these cases.

![Clients reach the API instances through nginx. The API checks rate limits in Redis and moves money in PostgreSQL. A worker publishes events to Kafka and stores notifications](assets/architecture.svg)

## Contents

- [What you can do](#what-you-can-do)
- [Try it](#try-it)
- [How it works](#how-it-works)
- [How money stays correct](#how-money-stays-correct)
- [Speed](#speed)
- [Assistant](#assistant)
- [Built with](#built-with)
- [Limitations](#limitations)

## What you can do

| Feature | Description |
|---|---|
| **Wallets** | Open wallets in Vietnamese đồng, add demo money, and see the balance and full history |
| **Transfers** | Send money to another wallet. The receiver gets a notification |
| **Shops** | Create a shop, invite people as owner or staff, and give the shop's own software a key to connect with |
| **Payments** | Pay a shop. The money is set aside at once, checked, then passed on or given back |
| **Refunds** | Give back all or part of a payment, never more than was paid |
| **Fair use** | Every shop and every user has a limit on requests per minute, so nobody can slow the system down for others |
| **Assistant** | Ask about your wallets in Vietnamese or English |

## Try it

You need [Docker](https://docs.docker.com/get-docker/), `curl` and `jq`.

```bash
git clone https://github.com/HoangThanhMan/ledgerly.git
cd ledgerly
docker compose --profile full up -d --wait
scripts/demo.sh
```

The demo plays a short story:

1. A user signs up, opens two wallets and adds 500,000 VND.
2. They send 150,000 VND, then send the very same request again. The money moves only once.
3. A notification about the transfer arrives.
4. A shop opens, gets paid, and refunds part of the payment.
5. A payment above the shop's limit waits until a person approves it.

To explore on your own, open http://localhost:8080/swagger-ui.html, where every operation is described and can be tried
in the browser. When you are done, stop everything with `docker compose --profile full down`.

## How it works

Follow the picture at the top:

- **The API** answers users and shops. Several copies can run side by side, and a load balancer (nginx) shares the work
  between them.
- **The worker** does what nobody needs to wait for: sending notifications, checking payments and cleaning up.
- **PostgreSQL** is the database. It holds every wallet and every movement of money.
- **Kafka** passes the news of each transfer to the part that writes notifications.
- **Redis** counts requests for the limits.

The parts can fail without taking the rest down. If the worker stops, transfers go on and the notifications arrive later.
If Redis stops, requests are let through without a limit instead of being refused.

### Sending money

![The client sends money with an idempotency key. One database transaction locks both wallets, writes entries that sum to zero, saves the event and keeps the response. Later the worker publishes the event to Kafka and stores one notification](assets/transfer.svg)

1. The request carries a unique key, so a repeated request is recognised.
2. Both wallets are locked, the money moves, and the result is saved. All of this happens together or not at all.
3. The sender gets the answer.
4. A little later, the worker picks up the news of the transfer.
5. It passes the news on through Kafka.
6. The receiver gets one notification, even if the news arrives twice.

### Paying a shop

![A pending payment holds the money. Within the plan's limit it is captured, over it an operator reviews it, and without a decision it is declined and the money goes back](assets/payment.svg)

The money is set aside first, so it cannot be spent twice. A payment within the shop's limit goes through on its own. A
larger one waits for a person to decide. If nobody decides in time, the money goes back: a payment is never let through by
accident.

## How money stays correct

Ledgerly uses double-entry bookkeeping, the method accountants use: whatever leaves one account must arrive in another,
so every movement adds up to zero.

| Promise | How it is kept |
|---|---|
| **Money never appears or vanishes** | The database refuses any movement that does not add up to zero, and past entries are never changed |
| **Nobody spends money they do not have** | A wallet is locked while it is charged, and the database refuses a negative balance |
| **Money set aside stays set aside** | It cannot be used until the payment is decided |
| **A payment is decided once** | If an approval and the deadline come at the same moment, exactly one wins |
| **Refunds never exceed the payment** | Two refunds that are too much together cannot both go through |
| **Trying again is safe** | A repeated request returns the first result and moves nothing |
| **Notifications are not lost or doubled when something fails** | The news of a transfer is saved together with the money, and the worker remembers what it has handled. News that Kafka can never accept is set aside and reported |
| **Private data stays private** | People see only their own wallets, and shops only their own keys, which are stored in scrambled form |

These promises are tested against a real database and a real Kafka, under conditions meant to break them: 200 senders using
the same few wallets at once, 200 payments from a wallet that can afford only 50, and crashes at the worst moment. A
thousand random sequences of operations are also compared, step by step, with a simple model of what should happen.

## Speed

At a steady 300 transfers a second for five minutes, half of the transfers finish in under 3 milliseconds (ms,
thousandths of a second), and 99 of 100 in about 31 ms or less.

| Run | Half are faster than | 95 of 100 are faster than | 99 of 100 are faster than |
|:-:|--:|--:|--:|
| 1 | 2.6 ms | 8.5 ms | 30.7 ms |
| 2 | 2.7 ms | 7.7 ms | 24.7 ms |
| 3 | 2.6 ms | 8.7 ms | 25.1 ms |

No request failed, and every transfer led to exactly one notification. One in twenty requests was a deliberate repeat. The
test ran on a laptop (Intel i7-11800H), with one copy of the API on two processor cores and everything else on the same
machine.

## Assistant

Ask in Vietnamese or English how much a wallet holds, which one holds the most, or what they hold in total. The assistant
looks up the answer in your wallets and remembers earlier conversations.

![The assistant asks an LLM, reads the wallets from the API with the user's own token and answers; there is no tool that moves money](assets/assistant.svg)

**It cannot move money.** It can only read, and only what you could see yourself. If someone hides instructions in a text to
trick it, the worst it can do is say something wrong.

The assistant is optional and needs a language model. The default is Groq, which has a free tier:

1. Get a key at https://console.groq.com/keys.
2. Copy the example settings with `cp assistant/.env.example assistant/.env` and put your key in the new file.
3. Start it with `docker compose --profile full --profile assistant up -d --wait --build`.

Other models work too, including ones that run on your own computer. The [assistant's guide](assistant/README.md) explains
how to choose one and how to ask questions.

## Built with

| Part | Technology |
|---|---|
| Main application | Java 25, Spring Boot 4 |
| Data and messages | PostgreSQL 18, Kafka 4, Redis 8 |
| Assistant | Python, FastAPI |
| Testing | JUnit 5, Testcontainers, jqwik, ArchUnit, k6 |
| Running and watching | Docker, nginx, OpenTelemetry, Grafana, GitHub Actions |

<details>
<summary>For developers</summary>

You need JDK 25 and Docker.

```bash
docker compose up -d --wait        # database, Kafka and Redis
./gradlew :ledger-app:bootRun      # the application on http://localhost:8080
./gradlew build                    # all checks and tests
```

To watch the system in Grafana, start it like this and open http://localhost:3000 (user `admin`, password `admin`):

```bash
LEDGERLY_PROFILES=compose,observability docker compose --profile full --profile observability up -d --wait
```

The passwords and secrets in this repository are for a local demo. Replace them before running it anywhere else.

</details>

## Limitations

- **Demo money only.** There is no connection to a bank.
- **One currency**, the Vietnamese đồng.
- **One check on payments**, the shop's limit. There is no fraud detection yet.
- **Shops are not notified** about payments. They have to look them up.
- **No request limit while Redis is down.** This is on purpose: serving people matters more than counting.
- **Not online yet.** It runs on your own computer.

## Author

[@HoangThanhMan](https://github.com/HoangThanhMan)
