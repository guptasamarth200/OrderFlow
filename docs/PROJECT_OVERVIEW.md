# OrderFlow: Project Overview

Labels: **IMPLEMENTED** · **PARTIALLY IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED**.
Source: original repository https://github.com/AdityaGupta2804/OrderFlow, commit `3799ee0`. Every statement here comes from reading that code.

## 1. What OrderFlow is

OrderFlow is the backend of a **crypto/stock exchange**, despite the name. The root `pom.xml` artifact is `realtime-trading-engine`.

Users:
- register
- deposit assets (e.g. USD, BTC)
- place BUY/SELL orders on pairs like `BTC-USD`

A **matching engine** pairs buyers with sellers using **price-time priority**: the best price first, and at the same price, the earliest order first. Wallets are then settled.

**It isn't an e-commerce system.** There's no cart, catalogue, coupon or payment gateway. The useful e-commerce analogies:
- wallet `available`/`reserved` ≈ inventory
- trade settlement ≈ payment
- order lifecycle ≈ order tracking

**Analogy.** A vegetable-market auctioneer. Sellers call out asking prices, buyers call out bids, and the auctioneer pairs the best bid with the best ask. Whoever called first at a price is served first.

## 2. Users and features

| Feature | Status |
|---|---|
| Register / login (BCrypt, JWT 15 min, refresh token stored as SHA-256) | IMPLEMENTED (no refresh/logout endpoint) |
| Deposit / withdraw / balances (no real payment; deposit credits any amount) | IMPLEMENTED |
| Place LIMIT / MARKET orders with an idempotency key | IMPLEMENTED (not safe for concurrent duplicates) |
| Reserve funds before matching | IMPLEMENTED |
| Price-time matching, partial fills, self-trade prevention | IMPLEMENTED + unit tested |
| Cancel order (asynchronous through Kafka) | IMPLEMENTED |
| Trade settlement into wallets | IMPLEMENTED (ordering race, finding #3) |
| Trade history, ticker, order-book depth | IMPLEMENTED |
| Notifications | PARTIALLY (logs only) |
| Gateway JWT check + Redis rate limit | IMPLEMENTED (filter ordering suspect, finding #14) |
| Role-based access (ADMIN) | NOT IMPLEMENTED (the role exists, nothing checks it) |
| Resource-level authorization (users only touch their own data) | NOT IMPLEMENTED (finding #1) |

## 3. Technology

Java 21 · Spring Boot 3.5.7 · Spring Cloud 2025.0.0 (Gateway, Eureka, Config) · Spring Data JPA/Hibernate · Flyway · MySQL 8.4 (4 databases) · Apache Kafka (Confluent 7.6.1, ZooKeeper) · Redis 7 · jjwt 0.12.6 · Micrometer/Prometheus/Grafana/Zipkin · Docker / docker-compose · JUnit 5 + AssertJ · Testcontainers (one disabled test).

## 4. Modules

| Module | Port | Responsibility | Store |
|---|---|---|---|
| `common` | — | Shared enums, Kafka event records, `JwtTokenService` | — |
| `api-gateway` | 8080 | Routing, JWT check, rate limiting | Redis |
| `auth-service` | 8081 | Register, login, tokens | authdb |
| `wallet-service` | 8082 | Balances, reserve/release, settlement, ledger | walletdb |
| `order-service` | 8083 | Order intake, idempotency, publish commands, apply status | orderdb |
| `matching-engine-service` | 8084 | In-memory order books, matching | memory |
| `trade-service` | 8085 | Store trades, trade history | tradedb |
| `market-data-service` | 8086 | Ticker, depth, recent trades | memory |
| `notification-service` | 8087 | Log notifications (stub) | — |
| `config-server` | 8888 | Shared config from `config-repo/` | files |
| `discovery-server` | 8761 | Eureka registry | — |

## 5. One-paragraph flow

The client calls the gateway, which routes to order-service. Order-service validates the order, calls wallet-service over HTTP to **reserve** funds, stores the order, and publishes `order-created` to Kafka, keyed by symbol. The matching engine consumes it and matches it in memory against its `TreeMap` order book. It publishes `trade-executed`, `order-status-updated` and `market-data-updated`. From there:
- wallet-service **settles** the trade
- order-service updates the order status
- trade-service stores the trade
- market-data-service updates the ticker and depth
- notification-service logs it

Details: [EXECUTION_FLOW.md](EXECUTION_FLOW.md).

## 6. Running it

Requirements: **Java 21**, Maven 3.9+, Docker Desktop. The README covers `mvn -T 1C clean package` and `docker compose up --build`.
State of the machine where these notes were written: Java **17** (too old for the project), no Docker, so the project hasn't been built or run here. The docs' Java practice files (`docs/lld`, `docs/dsa`) only need Java 17.

## 7. Tests

`OrderBookTest` (4 tests) covers:
- FIFO order at the same price with a partial fill
- the market-order remainder being cancelled
- a cancel attempt by the wrong user
- self-trade prevention

`AuthServiceMySqlIT` is `@Disabled`. There are no service, controller, repository or Kafka tests (see [INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md) §Testing).

## 8. Documentation map

| Doc | Purpose |
|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | Layers, dependency injection, SOLID, transactions, concurrency, API, security |
| [EXECUTION_FLOW.md](EXECUTION_FLOW.md) | Every feature traced from endpoint to DB, with failure paths |
| [DATABASE_DESIGN.md](DATABASE_DESIGN.md) | Schema, indexes, isolation, locking, 7 failure scenarios, fix designs |
| [DESIGN_PATTERNS.md](DESIGN_PATTERNS.md) | 13 patterns: used, missing, proposed |
| [LLD_PREPARATION.md](LLD_PREPARATION.md) + [`lld/`](lld/) | 7 LLD problems with runnable Java |
| [DSA_MAPPING.md](DSA_MAPPING.md) + [`dsa/`](dsa/) | Real DSA in the code + 23 practice problems |
| [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) | Scaling roadmap, Kafka, sharding, observability |
| [PROJECT_IMPROVEMENTS.md](PROJECT_IMPROVEMENTS.md) | All 16 findings with fixes, prioritized |
| [INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md) | Pitches, the hiring-manager kit, 113 questions |
