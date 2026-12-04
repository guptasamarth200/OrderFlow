# OrderFlow: Real-Time Trading Engine (study copy)

## About this repository

This is a study copy of [AdityaGupta2804/OrderFlow](https://github.com/AdityaGupta2804/OrderFlow). The application code is the original author's (see [ATTRIBUTION.md](ATTRIBUTION.md)). This copy adds an end-to-end audit of the codebase and interview-preparation notes, in [`docs/`](docs/README.md).

**What the system is:** a Java 21 / Spring Boot 3 / Kafka / MySQL microservices backend for an exchange. Users deposit funds and place limit and market orders. An in-memory matching engine pairs them by price-time priority, using a `TreeMap` of FIFO queues per symbol. Kafka events then settle wallets, store trades and update market data.

**What's in `docs/`:**

| Document | Contents |
|---|---|
| [Project overview](docs/PROJECT_OVERVIEW.md) | Features, modules, technology, status of each feature |
| [Architecture](docs/ARCHITECTURE.md) · [Execution flow](docs/EXECUTION_FLOW.md) | Layers, transactions, concurrency; every API traced to the database and back |
| [Database design](docs/DATABASE_DESIGN.md) | Indexes, isolation, locking, deadlocks, 7 failure scenarios, fix designs, SQL practice |
| [Design patterns](docs/DESIGN_PATTERNS.md) · [LLD](docs/LLD_PREPARATION.md) | 13 patterns; 7 LLD problems with [runnable, self-checking Java](docs/lld/) |
| [DSA mapping](docs/DSA_MAPPING.md) | The data structures actually used, plus [23 practice problems](docs/dsa/DsaPractice.java) |
| [System design](docs/SYSTEM_DESIGN.md) | Scaling roadmap, Kafka, sharding, observability, idempotency |
| [Improvements](docs/PROJECT_IMPROVEMENTS.md) · [Interview kit](docs/INTERVIEW_QUESTIONS.md) | 16 findings with fixes; pitches and 113 interview questions |

**Main audit findings** (from reading the code; details and fixes in [PROJECT_IMPROVEMENTS.md](docs/PROJECT_IMPROVEMENTS.md)):
- Two identical order requests arriving at the same moment can both reach the matching engine. Hibernate postpones the INSERTs until commit, so both requests reserve funds and publish to Kafka before the unique key rejects one of them.
- Writes to the database and to Kafka aren't atomic, which is the dual-write problem. The proposed fix is a transactional outbox.
- Settlement and reservation release travel on different Kafka topics, so they can be processed in the wrong order.
- The API takes `userId` from the request instead of the JWT, so users can reach other users' data (IDOR).

**Run the practice code** (Java 17+): `java docs/dsa/DsaPractice.java`, `java docs/lld/OrderMatchingLld.java`

---

*The original README follows, unchanged.*

# Real-Time Trading Engine

Production-style backend for a crypto/stock exchange: order placement, wallet reservation, in-memory price-time matching, trade persistence, market data, notifications, observability, and Spring Cloud infrastructure.

## 1. High-Level Architecture

```mermaid
flowchart LR
    client[Clients] --> gateway[API Gateway JWT + Rate Limits]
    gateway --> auth[Auth Service]
    gateway --> wallet[Wallet Service]
    gateway --> orders[Order Service]
    gateway --> trades[Trade Service]
    gateway --> market[Market Data Service]
    orders -->|reserve funds| wallet
    orders -->|order-created keyed by symbol| kafka[(Kafka)]
    orders -->|order-cancelled keyed by symbol| kafka
    kafka --> engine[Matching Engine]
    engine -->|trade-executed| kafka
    engine -->|order-status-updated| kafka
    engine -->|market-data-updated| kafka
    kafka --> trades
    kafka --> market
    kafka --> notify[Notification Service]
    auth --> authdb[(Auth DB)]
    wallet --> walletdb[(Wallet DB)]
    orders --> orderdb[(Order DB)]
    trades --> tradedb[(Trade DB)]
    config[Config Server] --> gateway
    discovery[Eureka] --> gateway
    redis[(Redis)] --> gateway
    prom[Prometheus] --> gateway
```

## 2. Service Responsibilities

- `api-gateway`: External entrypoint, JWT validation, Redis-backed rate limiting, route fan-out.
- `auth-service`: Registration, login, BCrypt password hashing, JWT access tokens, refresh-token storage.
- `wallet-service`: Deposits, withdrawals, pessimistic balance locks, order reservations, release on cancel, audit ledger.
- `order-service`: Order validation, idempotency key handling, lifecycle storage, wallet reservation, Kafka command publication.
- `matching-engine-service`: Per-symbol in-memory order books, strict price-time matching, partial fills, cancellations, trade/depth/status events.
- `trade-service`: Idempotent trade persistence and trade-history APIs.
- `market-data-service`: In-memory ticker, top-of-book/depth, recent-trade cache.
- `notification-service`: Stub consumer for order/trade notifications.

## 3. Database Design

Each stateful service owns a separate MySQL schema. UUIDs are stored as `char(36)` for readability in a resume/demo setup; a latency-sensitive production deployment can switch to `binary(16)` with application-side UUID encoding to reduce index size.

Auth:
- `users(id, email, password_hash, role, enabled, created_at)`
- `roles(name, created_at)`
- `refresh_tokens(id, user_id, token_hash, expires_at, revoked_at)`

Wallet:
- `wallets(id, user_id, asset, available, reserved, version, updated_at)`
- `wallet_transactions(id, user_id, asset, available_delta, reserved_delta, reason, reference_id, created_at)`
- `balance_reservations(id, user_id, order_id, asset, amount, status, created_at)`

Orders:
- `orders(id, user_id, symbol, side, type, quantity, price, filled_quantity, status, created_at, updated_at)`
- `order_events(id, order_id, status, reason, created_at)`
- `idempotency_keys(id, user_id, idempotency_key, order_id, created_at)`

Trades:
- `trades(id, symbol, buy_order_id, sell_order_id, buyer_user_id, seller_user_id, quantity, price, executed_at)`

All service schemas include indexes for primary query paths and unique constraints where correctness depends on them.

## 4. Kafka Topic Design

| Topic | Key | Producer | Consumers | Purpose |
| --- | --- | --- | --- | --- |
| `order-created` | `symbol` | Order Service | Matching Engine | Accepted orders in symbol order |
| `order-cancelled` | `symbol` | Order Service | Matching Engine | Cancel commands routed to same symbol partition |
| `order-status-updated` | `symbol` | Matching Engine | Order/Notification | NEW, PARTIALLY_FILLED, FILLED, CANCELLED |
| `trade-executed` | `symbol` | Matching Engine | Trade, Market Data, Notification | Executed trades |
| `market-data-updated` | `symbol` | Matching Engine | Market Data | Top levels after book mutation |
| `wallet-events` | `userId` | Wallet Service | Audit/Notification extension | Balance changes |
| `trading-dead-letter` | original key | Consumers | Operators | Poison messages |

Using `symbol` as key preserves per-symbol order. Horizontal scale is done by assigning Kafka partitions/symbols to engine instances; only one consumer instance owns a symbol partition at a time.

## 5. Matching Engine Design

The book uses:

```text
bids: TreeMap<BigDecimal, ArrayDeque<BookOrder>> sorted high price first
asks: TreeMap<BigDecimal, ArrayDeque<BookOrder>> sorted low price first
orderIndex: HashMap<orderId, RestingOrderLocation>
```

FIFO is preserved because each price level is an `ArrayDeque`; new resting orders append at the tail and matching consumes from the head. The best bid/ask lookup is `TreeMap.firstEntry()`, which is O(log n) for price insertion/removal and O(1) for the current best entry. A `PriorityQueue` can expose best price cheaply, but cancellation and partial quantity updates create stale-heap entries or require an auxiliary invalidation layer; `TreeMap + deque + index` is easier to reason about for exchange correctness.

Concurrency model:
- Kafka partitions are keyed by symbol.
- Inside the JVM, each `OrderBook` synchronizes its mutation methods, creating a single-writer critical section per symbol.
- Different symbols can match concurrently because books are stored independently in a `ConcurrentHashMap`.
- The matching path does no database calls.
- Status events are consumed by Order Service to update durable lifecycle state and by Wallet Service to release remaining terminal reservations.

Market order behavior:
- A market order crosses until the opposite side is empty.
- Any unfilled market remainder is cancelled, not rested.
- Market buys require a max price/notional guard at order acceptance in this implementation.

Self-trading:
- The engine currently prevents matching if the best opposite order belongs to the same user and leaves the incoming order unmatched at that point. Production systems often use configurable self-trade prevention policies such as cancel-newest, cancel-oldest, or decrement-and-cancel.

Recovery model:
- The event log is Kafka. On restart, the engine rebuilds in-memory state by replaying `order-created` and `order-cancelled` for assigned partitions.
- For faster restart, add periodic compacted snapshots per symbol: `symbol`, sequence/offset, bids, asks, and order index. Restore latest snapshot, then replay Kafka from the recorded offset.
- Trade and order-status topics are idempotent downstream because events carry UUID identifiers.

## 6. Project Structure

```text
realtime-trading-engine/
  common/
  api-gateway/
  auth-service/
  wallet-service/
  order-service/
  matching-engine-service/
  trade-service/
  market-data-service/
  notification-service/
  config-server/
  discovery-server/
  docker-compose.yml
  postman/
```

## 7. Main APIs

Register:

```http
POST /auth/register
{"email":"ada@example.com","password":"correct-horse-battery"}
```

Response:

```json
{
  "userId": "b454f7fe-e46e-482b-bbd1-f96d5d2bd111",
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "refreshToken": "6ef43b4f-... .b9422df6-...",
  "role": "USER"
}
```

Deposit:

```http
POST /wallet/deposit
{"userId":"<uuid>","asset":"USD","amount":100000}
```

Response:

```json
{
  "id": "d51f3bf8-e67e-4cc1-b9dd-fc6614ccedbd",
  "userId": "b454f7fe-e46e-482b-bbd1-f96d5d2bd111",
  "asset": "USD",
  "available": 100000.000000000000000000,
  "reserved": 0E-18
}
```

Place limit order:

```http
POST /orders
{"userId":"<uuid>","symbol":"BTC-USD","side":"BUY","type":"LIMIT","quantity":1.5,"price":65000,"idempotencyKey":"client-key-001"}
```

Response:

```json
{
  "id": "6e0ad438-b7a0-4266-a7ad-e7120c8c42d0",
  "userId": "b454f7fe-e46e-482b-bbd1-f96d5d2bd111",
  "symbol": "BTC-USD",
  "side": "BUY",
  "type": "LIMIT",
  "quantity": 1.5,
  "price": 65000,
  "filledQuantity": 0,
  "status": "NEW",
  "createdAt": "2026-04-21T04:25:00Z"
}
```

Cancel:

```http
DELETE /orders/{orderId}?userId=<uuid>
```

Read APIs:
- `GET /orders/open?userId=<uuid>`
- `GET /orders/history?userId=<uuid>`
- `GET /trades/{symbol}`
- `GET /trades/user/{userId}`
- `GET /market-data/ticker/{symbol}`
- `GET /market-data/order-book/{symbol}`
- `GET /market-data/trades/{symbol}`

## 8. Sequence Diagrams

Place order:

```mermaid
sequenceDiagram
    participant C as Client
    participant G as Gateway
    participant O as Order Service
    participant W as Wallet Service
    participant K as Kafka
    C->>G: POST /orders
    G->>G: JWT + rate limit
    G->>O: PlaceOrderRequest
    O->>O: validate + idempotency check
    O->>W: reserve funds
    W->>W: lock wallet row + reserve
    W-->>O: reservation accepted
    O->>O: persist order + idempotency key
    O->>K: order-created keyed by symbol
    O-->>C: accepted order
```

Trade execution:

```mermaid
sequenceDiagram
    participant K as Kafka
    participant M as Matching Engine
    participant W as Wallet Service
    participant T as Trade Service
    participant MD as Market Data
    participant N as Notification
    K->>M: order-created
    M->>M: match TreeMap + FIFO queues
    M->>K: trade-executed
    M->>K: order-status-updated
    M->>K: market-data-updated
    K->>T: trade-executed
    K->>W: settle trade balances
    K->>MD: trade/depth events
    K->>N: status/trade events
```

Cancel:

```mermaid
sequenceDiagram
    participant C as Client
    participant O as Order Service
    participant K as Kafka
    participant M as Matching Engine
    participant W as Wallet Service
    C->>O: DELETE /orders/{id}
    O->>K: order-cancelled keyed by symbol
    K->>M: cancel command
    M->>M: remove from orderIndex + price queue
    M->>K: order-status-updated CANCELLED
    O->>W: release reservation (compensating action extension)
```

## 9. Consistency, Idempotency, Reliability

- Wallet reserve happens before order publication. If publication fails, a compensating release is required; production would use an outbox table in Order Service to atomically persist order and pending Kafka event, then publish asynchronously.
- Idempotency keys are stored per user in `idempotency_keys`; duplicate requests return the original order.
- Consumers process at least once and downstream writes use event IDs to avoid duplicate trade insertion.
- DLQ topics are defined for poison events. Production should wire a `DefaultErrorHandler` per consumer group.
- Wallet Service consumes `trade-executed` to consume reserved balances and credit the counter-asset for buyer and seller.
- Matching Engine avoids DB calls in the hot path; databases are downstream stores of record for account/order/trade history.

## 10. Run Locally

Follow these steps from a terminal on your machine.

### Step 1: Prerequisites

Install or verify:

- Java 21
- Maven 3.9+
- Docker Desktop
- Docker Compose v2

Check versions:

```bash
java -version
mvn -version
docker --version
docker compose version
```

Docker Desktop should be running before you start the project.

### Step 2: Open the project folder

```bash
cd "/Users/archismandas/Documents/New project/realtime-trading-engine"
```

### Step 3: Build and run tests

```bash
mvn -T 1C clean package
```

Expected result:

```text
BUILD SUCCESS
```

This also runs the matching-engine unit tests. The disabled Testcontainers integration test is only a skeleton and will not run unless you explicitly enable it.

### Step 4: Start all infrastructure and services

```bash
docker compose up --build
```

Keep this terminal open. The first run can take a while because Docker builds every service image and downloads base images.

To run in the background instead:

```bash
docker compose up --build -d
```

### Step 5: Check containers are running

Open a second terminal and run:

```bash
cd "/Users/archismandas/Documents/New project/realtime-trading-engine"
docker compose ps
```

You should see services for Kafka, Redis, MySQL databases, the gateway, and the trading microservices.

Useful local URLs:

- API Gateway: `http://localhost:8080`
- Auth Service: `http://localhost:8081`
- Wallet Service: `http://localhost:8082`
- Order Service: `http://localhost:8083`
- Matching Engine: `http://localhost:8084`
- Trade Service: `http://localhost:8085`
- Market Data Service: `http://localhost:8086`
- Notification Service: `http://localhost:8087`
- Eureka: `http://localhost:8761`
- Prometheus: `http://localhost:9090`
- Grafana: `http://localhost:3000`
- Zipkin: `http://localhost:9411`

### Step 6: Smoke test through direct service ports

The gateway requires JWT authentication for non-auth routes. For the fastest local smoke test, call service ports directly first.

Register a user:

```bash
curl -X POST http://localhost:8081/auth/register \
  -H "Content-Type: application/json" \
  -d '{"email":"ada@example.com","password":"correct-horse-battery"}'
```

Copy the `userId` from the response. Deposit quote currency for a buyer:

```bash
curl -X POST http://localhost:8082/wallet/deposit \
  -H "Content-Type: application/json" \
  -d '{"userId":"PASTE_USER_ID_HERE","asset":"USD","amount":100000}'
```

Deposit base asset for a seller. You can register another user or reuse a different UUID from a second registration:

```bash
curl -X POST http://localhost:8082/wallet/deposit \
  -H "Content-Type: application/json" \
  -d '{"userId":"PASTE_SELLER_USER_ID_HERE","asset":"BTC","amount":5}'
```

Place a sell limit order:

```bash
curl -X POST http://localhost:8083/orders \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"PASTE_SELLER_USER_ID_HERE",
    "symbol":"BTC-USD",
    "side":"SELL",
    "type":"LIMIT",
    "quantity":1,
    "price":65000,
    "idempotencyKey":"sell-001"
  }'
```

Place a matching buy limit order:

```bash
curl -X POST http://localhost:8083/orders \
  -H "Content-Type: application/json" \
  -d '{
    "userId":"PASTE_BUYER_USER_ID_HERE",
    "symbol":"BTC-USD",
    "side":"BUY",
    "type":"LIMIT",
    "quantity":1,
    "price":65000,
    "idempotencyKey":"buy-001"
  }'
```

Check recent trades:

```bash
curl http://localhost:8085/trades/BTC-USD
```

Check market data:

```bash
curl http://localhost:8086/market-data/order-book/BTC-USD
curl http://localhost:8086/market-data/ticker/BTC-USD
curl http://localhost:8086/market-data/trades/BTC-USD
```

### Step 7: Use the API Gateway with JWT

Register or log in through the gateway:

```bash
curl -X POST http://localhost:8080/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"ada@example.com","password":"correct-horse-battery"}'
```

Copy the `accessToken`, then call protected routes:

```bash
curl http://localhost:8080/orders/open?userId=PASTE_USER_ID_HERE \
  -H "Authorization: Bearer PASTE_ACCESS_TOKEN_HERE"
```

The Postman collection is available at:

```text
postman/realtime-trading-engine.postman_collection.json
```

### Step 8: Stop the project

If the stack is running in the foreground, press `Ctrl+C`.

If it is running in the background:

```bash
docker compose down
```

To also remove local database volumes and start from a clean state:

```bash
docker compose down -v
```

### Troubleshooting

- If a port is already in use, stop the conflicting local app or change the mapped port in `docker-compose.yml`.
- If services start before Kafka/MySQL is ready, wait a few seconds; Spring services usually retry during startup. If needed, restart with `docker compose restart`.
- View logs for one service:

```bash
docker compose logs -f order-service
docker compose logs -f matching-engine-service
```

- Rebuild from scratch:

```bash
docker compose down -v
mvn -T 1C clean package
docker compose up --build
```

## 11. Tests

`matching-engine-service/src/test/java/.../OrderBookTest.java` covers strict FIFO at the same price, partial fills, market-order remainder cancellation, unauthorized cancel safety, and self-trade prevention. `auth-service/src/test/java/.../AuthServiceMySqlIT.java` is a disabled Testcontainers integration-test skeleton for Docker-backed CI expansion.
