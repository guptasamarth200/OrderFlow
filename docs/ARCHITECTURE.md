# OrderFlow Architecture

Labels: **IMPLEMENTED** · **PARTIALLY IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED**.

## 1. System view

```mermaid
flowchart LR
    C[Client] --> GW[API Gateway :8080<br/>JWT + Redis rate limit]
    GW --> AUTH[auth-service]
    GW --> WAL[wallet-service]
    GW --> ORD[order-service]
    GW --> TRD[trade-service]
    GW --> MD[market-data-service]
    ORD -- "HTTP POST /wallet/reserve (blocking)" --> WAL
    ORD -- "order-created / order-cancelled (key=symbol)" --> K[(Kafka, 12 partitions/topic)]
    K --> ME[matching-engine<br/>in-memory OrderBook per symbol]
    ME -- "trade-executed / order-status-updated / market-data-updated" --> K
    K --> WAL & ORD & TRD & MD & N[notification-service]
    AUTH --> ADB[(authdb)]
    WAL --> WDB[(walletdb)]
    ORD --> ODB[(orderdb)]
    TRD --> TDB[(tradedb)]
```
**Communication.** Synchronous HTTP where the caller needs an answer now (client requests, and the funds reservation). Asynchronous Kafka for everything after an order is accepted.
**Why split the engine out:** it's stateful, in-memory, latency-critical, and makes no database calls. The order/wallet split is the expensive one: it creates the dual-write problem (finding #2).
**Alternative:** a modular monolith for orders + wallet (one ACID transaction) plus a separate engine. See [SYSTEM_DESIGN.md §3](SYSTEM_DESIGN.md).

## 2. Layering inside a service (IMPLEMENTED)

`Controller (@RestController, @Valid) → Service (@Service, @Transactional) → Repository (Spring Data JPA) → MySQL`, plus `@KafkaListener consumer → Service`.

| Layer | order-service example |
|---|---|
| DTO | `PlaceOrderRequest`, `OrderResponse` (records) |
| Controller | `OrderController` |
| Service | `OrderService` |
| Repository | `OrderRepository`, `OrderEventRepository`, `IdempotencyKeyRepository` |
| Entity | `OrderEntity`, `OrderEventEntity`, `IdempotencyKey` |
| Consumer | `OrderStatusConsumer` |
| Errors | `GlobalExceptionHandler` (`@RestControllerAdvice`) |

Layer leaks: `TradeController` returns `TradeEntity` and `WalletController` returns `Wallet`/`BalanceReservation`. These are entities going out as JSON with no response DTO (PARTIALLY).

## 3. Dependency injection (IMPLEMENTED)

Constructor injection everywhere, with `final` fields and no field `@Autowired`. Beans come from component scanning, `@Bean` factory methods (`SecurityConfig.passwordEncoder()` → `BCryptPasswordEncoder(12)`, `jwtTokenService(...)`), and Spring Data-generated repository implementations. `common` has no Spring annotations; each service creates `JwtTokenService` with a `@Bean` method.

## 4. Interfaces

Interfaces exist where the framework provides them: repositories, `PasswordEncoder`, `KeyResolver`, `WebFilter`, `CommonErrorHandler`. There are **no service interfaces** and **no abstractions over the outside world**: `OrderService` uses `WebClient` and `KafkaTemplate` directly. PROPOSED: `WalletClient` and `OrderEventPublisher` interfaces ([DESIGN_PATTERNS.md §7](DESIGN_PATTERNS.md)).

## 5. OOP

| Principle | Good | Weak |
|---|---|---|
| Encapsulation | `BookOrder.remainingQuantity` changes only through `fill()` | Every entity has public setters (an anemic domain model). `Wallet`'s non-negative rule lives in `WalletService` and the DB `CHECK`, not in `Wallet`. |
| Abstraction | `JwtTokenService` hides jjwt | — |
| Inheritance | Minimal (repositories, one exception) | — |
| Polymorphism | `PasswordEncoder`, `KafkaTemplate<String,Object>` | Order types handled with `if (type == MARKET)` |

## 6. SOLID scorecard

| | Verdict | Evidence |
|---|---|---|
| S | ⚠️ | `OrderBook` is focused; `OrderService.place` does 6 jobs |
| O | ❌ | A new order type means editing `OrderBook.add`/`crosses` |
| L | ➖ | Hardly any subtyping |
| I | ⚠️ | `JpaRepository` exposes `deleteAll()` and more to every service |
| D | ⚠️ | `AuthService → PasswordEncoder` ✅; `OrderService → WebClient/KafkaTemplate` ❌ |

## 7. Transactions (details: [DATABASE_DESIGN.md §1.5](DATABASE_DESIGN.md))

- `@Transactional` methods:
  - order-service: `place`, `cancel`, `applyStatus`
  - wallet-service: `deposit`, `withdraw`, `reserve`, `release`, `releaseTerminalReservation`, `applyTrade`
  - auth-service: `register`, `login`
  - trade-service: `persist`
- Defaults: `REQUIRED` propagation; the DB's isolation level (MySQL REPEATABLE READ); rollback on runtime exceptions.
- Self-invocation: `releaseTerminalReservation → this.release` bypasses the proxy. Harmless here, but a classic trap.
- Dirty checking: `deposit` never calls `save()`; Hibernate flushes the managed `Wallet` at commit.
- **`place()` holds a DB connection during a blocking HTTP call**, and sends to Kafka before its DB commit (dual write).
- `open-in-view: false` in every service ✅.
- Pre-assigned UUID IDs → `save()` does `merge()` → an extra SELECT, and the INSERT is deferred to flush/commit (this causes finding #10).

## 8. Exception handling

| Exception | Response | Correct? |
|---|---|---|
| `MethodArgumentNotValidException` | 400 `{errors}` | ✅ |
| `IllegalArgumentException` | 400 `{error}` | ✅ |
| `NoSuchElementException` | 400 | ❌ should be 404 |
| `DuplicateOrderException` | caught in the controller → 200 with the original order | ✅ intent; uses exceptions for control flow |
| `WebClientResponseException` (insufficient funds at the wallet) | **500** | ❌ |
| `DataIntegrityViolationException` | 500 | ❌ |

There are 3 duplicated handlers (auth, wallet, order); trade and market-data have none. On the Kafka side, only wallet-service has a `DefaultErrorHandler` + DLQ (5 retries, 1 s apart).

## 9. API design

Resource nouns and correct verbs ✅, idempotent order creation ✅. Gaps:
- `POST` returns 200 instead of 201
- cancel returns 200 instead of 202
- `userId` comes from the client (IDOR)
- no pagination and no `/v1`
- an unknown ticker returns 200 with an empty body
- `/order-book` and `/depth` are duplicate routes

## 10. Security

BCrypt-12 ✅ · JWT HS256 with a shared secret (demo default hardcoded) · refresh token hashed ✅ but unused · gateway authentication ✅ (filter ordering suspect, #14) · **no authorization** (#1) · internal wallet endpoints routable (#11) · service ports exposed · no TLS.

## 11. Concurrency model (IMPLEMENTED)

| Mechanism | Where | Protects |
|---|---|---|
| Kafka key = symbol | all engine topics | one partition per symbol → ordered processing |
| `ConcurrentHashMap.computeIfAbsent` | `MatchingEngineService.books` | creating one book per symbol |
| `synchronized` on `OrderBook.add/cancel/depth` | `OrderBook` | create and cancel arrive on **different topics**, so possibly different threads |
| `SELECT … FOR UPDATE` | `WalletRepository.lockByUserIdAndAsset` | no double spending |
| `@Version` | `Wallet` | safety net for optimistic locking |
| Unique constraints | idempotency, wallet, reservation | check-then-insert races |
| Concurrent collections | `MarketDataService` | HTTP readers vs. Kafka writers |
| Immutable records | all events and DTOs | safe sharing |

Risks: `applyTrade` lock-order deadlock; the gap-lock deadlock in `lockOrCreate`; ordering across topics (#3, #4).

## 12. Performance profile

The engine is CPU-only and fast. Its costs: best price O(log P), cancel O(log P + k), depth recomputed on every order. The services are I/O-bound: extra merge SELECTs, no JDBC batching, an HTTP call inside a transaction, a Hikari pool of 10, no pagination, no caching. See [DSA_MAPPING.md §C](DSA_MAPPING.md) and [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md).
