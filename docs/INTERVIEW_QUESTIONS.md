# Interview Kit: OrderFlow

Part 1 is the hiring-manager kit (pitches, your role, challenges, decisions, limitations). Part 2 is 113 questions in 16 categories.
Each question has: **A** = expected answer · **Why** = explanation · **Ref** = where it lives in the project · **Follow-up → strong answer**.

> **Honesty rule for every answer.** OrderFlow was written by the original author (github.com/AdityaGupta2804/OrderFlow). Say **"I studied / audited / extended"**, never "I built", unless it's a commit you made after the `upstream-baseline` tag. Interviewers check, and one overclaim undoes everything else you say.

---

# Part 1: Hiring-manager kit

## A. 30-second introduction
"I've been studying OrderFlow, an open-source backend for a crypto exchange built with Java 21, Spring Boot, Kafka and MySQL. Users deposit funds and place buy and sell orders. A matching engine pairs them in memory using price-time priority, with a TreeMap of FIFO queues, and Kafka events then settle wallets, record trades and update market data. I traced every flow from API to database and found 16 issues, the most serious being a race where two identical requests can execute an order twice. I also designed fixes such as an outbox and idempotent consumers."

## B. 1-minute explanation
Add to A:
- **The architecture:** nine Spring Boot services behind a gateway with JWT and a Redis rate limiter. Each service has its own MySQL database. Kafka topics are keyed by symbol, so every order for BTC-USD is processed in sequence by one engine thread, without locks.
- **The money-safety idea:** funds are **reserved** before an order reaches the engine, using `SELECT … FOR UPDATE` on the wallet row, so no one can double-spend.
- **What you did:** audited it end to end, wrote design and failure-mode documentation, and implemented the improved designs as runnable Java with tests (strategy-based matching policies, an order state machine, deadlock-free inventory reservation).

## C. 3-minute explanation (structure)
1. **Problem** (20 s): an exchange needs correct, fast and fair matching, and must never create or lose money.
2. **Architecture** (40 s): gateway → auth / wallet / order services → Kafka → matching engine → settlement, trades, market data, notifications. Database per service.
3. **The order's journey** (60 s): validate → idempotency check → reserve funds (HTTP to the wallet, row lock) → save → publish `order-created` keyed by symbol → engine matches (best price, then oldest; trade at the maker's price) → events → wallet settles, the leftover reservation is released.
4. **Engineering highlights** (30 s): single writer per symbol; `BigDecimal`/`DECIMAL(38,18)`; reserve before match; idempotency keys; the matching path makes no database calls.
5. **What I found** (30 s): the dual write between DB and Kafka; settlement/release ordering across topics; the duplicate-request phantom order; missing authorization (IDOR).

## D. 5-minute technical deep dive (pick 2 to go deep on)
- **Matching engine:** `TreeMap<BigDecimal, ArrayDeque<BookOrder>>` with `reverseOrder()` for bids, a `HashMap` index for cancels, `synchronized` because create and cancel arrive on different topics. Complexity: best price O(log P), fill O(1), cancel O(log P + k). Why not a heap: cancels would be O(n).
- **Money consistency:** reserve → match → settle by events; `CHECK (available >= 0)`; the ledger in `wallet_transactions`; reconciliation queries (I1–I3); the settlement/release race and its fix (one match event per batch).
- **Placement reliability:** the deferred-INSERT behaviour of `merge()`, the phantom order, claim-the-key-first, the outbox.

## E. Architecture and flow
Use [ARCHITECTURE.md §1](ARCHITECTURE.md) (draw the system diagram from memory) and the worked example in [EXECUTION_FLOW.md §5](EXECUTION_FLOW.md) (S sells 1 @ 65,000, B buys @ 65,100, the trade executes at 65,000, and B gets 100 USD back).

## F. My role and contribution (fill in honestly; don't invent)
| | Original author | Me |
|---|---|---|
| All services, schema, Kafka design, matching engine, `OrderBookTest` | ✅ | — |
| End-to-end code audit, 16 documented findings with severity | — | ✅ (in `docs/`) |
| Architecture, flow, database and system-design documentation | — | ✅ |
| Runnable LLD designs + DSA practice (all checks passing) | — | ✅ (`docs/lld`, `docs/dsa`) |
| Fix designs (outbox, ordering, idempotency, authorization) | — | ✅ designed, ❌ **not yet implemented** |
| Code fixes in the services | — | ❌ none yet. Update this row only after real commits. |

**On using AI tools:** if you used an AI assistant to speed up the analysis, it's fine to say so. **Only claim findings you've personally re-verified in the code and can explain without notes.** A good answer: "I used an assistant to move faster through the codebase, then traced each finding myself; for example, finding #10 comes from Hibernate deferring INSERTs when the ID is pre-assigned. Here's how I'd prove it with a test."

## G. Technical challenges and how the code solves them
| Challenge | Solution in the code | Trade-off |
|---|---|---|
| Ordered matching without lock contention | Kafka key = symbol → one partition → one thread per symbol | A hot symbol is capped at one thread |
| Never double-spend | Reserve before matching; `SELECT … FOR UPDATE`; DB `CHECK` | A synchronous HTTP hop inside the order transaction |
| Fair, fast book | TreeMap of FIFO queues + index | Cancel isn't O(1) |
| Duplicate client retries | `idempotency_keys` unique (user, key) | Not safe for concurrent duplicates (#10) |
| Latency | No DB in the engine; events afterwards | State only in memory; no recovery (#5) |
| Exact money | `BigDecimal` / `DECIMAL(38,18)` | Slower than `long` fixed-point |
| Price improvement | Settle at the trade price; release the leftover on a terminal status | Depends on event ordering (#3) |

## H. Key decisions and trade-offs
Microservices vs. a monolith · Kafka vs. RabbitMQ (replay, per-key order) · TreeMap vs. heap · pessimistic vs. optimistic locking (hot wallet rows → pessimistic) · choreography vs. orchestration · HS256 shared secret vs. RS256 · in-memory market data vs. Redis · `CHAR(36)` vs. `BINARY(16)` UUIDs. Each has a row in [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) or [DATABASE_DESIGN.md](DATABASE_DESIGN.md).

## I. Limitations (say these before they're found)
No authorization (IDOR) · dual write · cross-topic ordering races · no engine recovery · only one real test class · single-node Kafka and MySQL · no pagination · market data can't run as several instances · gateway JWT filter ordering suspect. Full list: [PROJECT_IMPROVEMENTS.md](PROJECT_IMPROVEMENTS.md).

## J. Future improvements
The ordered plan in [PROJECT_IMPROVEMENTS.md §3](PROJECT_IMPROVEMENTS.md): verify #14 → error mapping → validation → protection price → claim-the-key-first → match-batch event → authorization → outbox → single command topic → deterministic engine with snapshots.

---

# Part 2: Question bank (113)

## 1. Project fundamentals (10)

**Q1. What does OrderFlow do, in one sentence?**
A: It's the backend of an exchange: users deposit, place limit and market orders, and an in-memory engine matches them with price-time priority, then settles wallets through Kafka events.
Why: start with the domain, not the tech stack.
Ref: [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md).
Follow-up: "Is it an e-commerce order system?" → No, there's no cart or catalogue. The closest parallels are wallet reservations ≈ inventory and settlement ≈ payment.

**Q2. Walk me through placing an order.**
A: Gateway (JWT, rate limit) → `OrderService.place`: idempotency lookup, validate, build the entity, reserve funds through HTTP to the wallet (row lock), publish `order-created` keyed by symbol, commit, return NEW.
Why: knowing the real sequence (wallet commit → Kafka send → order commit) shows you've read the code.
Ref: `OrderService.place`.
Follow-up: "What if Kafka is down?" → The send is asynchronous and its result is ignored, so the order commits as NEW and the funds stay reserved, but the engine never gets it. Fix: an outbox.

**Q3. How does matching work?**
A: `OrderBook.add`: while the incoming order has quantity and the best opposite price crosses, fill against the oldest order at that price. The trade happens at the resting order's price. A LIMIT remainder rests; a MARKET remainder is cancelled.
Ref: `OrderBook.add`.
Follow-up: "Why the resting order's price?" → The maker set that price first; the taker accepted at least that. It's standard exchange practice, and it gives the taker any price improvement.

**Q4. Why reserve funds before matching?**
A: The engine has no database access, so it can't check balances. Reserving first guarantees every order on the book is fully funded, so no trade can fail for lack of money.
Ref: `WalletService.reserve`.
Follow-up: "What happens to unused reserved funds?" → On FILLED/CANCELLED, `releaseTerminalReservation` returns the leftover. Ordering race: #3.

**Q5. What's price-time priority?**
A: Better price first (highest bid, lowest ask). At the same price, the earlier order first.
Ref: TreeMap (price) + ArrayDeque (time).
Follow-up: "Name an alternative." → Pro-rata, where fills at a price level are split by order size. Used in some futures markets.

**Q6. How are order statuses kept up to date?**
A: The engine emits `OrderStatusEvent`s. `OrderStatusConsumer` → `applyStatus` overwrites the status and filled quantity and appends an `order_events` row.
Follow-up: "Weakness?" → No dedupe, no sequence number, no transition rules. Fix: the State pattern + a conditional update on `last_sequence`.

**Q7. What happens on cancel?**
A: Order-service checks ownership and publishes `order-cancelled`. The engine removes the order from the book and emits CANCELLED. Order and wallet react. The API returns 200 before any of this happens.
Follow-up: "Is 200 right?" → No: 202 Accepted, because the result is asynchronous.

**Q8. Which data stores exist, and why separate databases?**
A: Four MySQL databases (auth, wallet, order, trade), Redis for rate limiting, and in-memory state in the engine and market-data. Database per service gives independent schemas and deployment.
Follow-up: "Cost?" → No cross-service transactions or joins. You need events, sagas and reconciliation.

**Q9. What's the most serious issue you found?**
A: #10: two concurrent identical order requests both pass the idempotency check. Because Hibernate defers INSERTs, both reserve funds and publish to Kafka before one commit fails on the unique key. The engine then trades an order that doesn't exist in the database.
Ref: [PROJECT_IMPROVEMENTS.md](PROJECT_IMPROVEMENTS.md).
Follow-up: "How would you prove it?" → An integration test (Testcontainers MySQL + Kafka) firing two identical requests through a `CountDownLatch`, asserting one Kafka message and one reservation.

**Q10. What would you change first, and why?**
A: Correctness before scale. First verify the gateway JWT ordering (#14), because it may block every protected route. Then fix error mapping, then idempotency (#10), then the settlement ordering (#3).
Follow-up: "Why not microservices → monolith first?" → A bigger change with more risk. Fix the bugs that lose money first.

## 2. Java (8)

**Q11. Why `BigDecimal` and not `double` for money?**
A: `double` is binary floating point; 0.1 has no exact representation, so errors accumulate. `BigDecimal` is exact decimal.
Ref: every money and quantity field; `DECIMAL(38,18)`.
Follow-up: "`equals` vs `compareTo` on BigDecimal?" → `new BigDecimal("1.0").equals(new BigDecimal("1.00"))` is **false** because scale differs; `compareTo` returns 0. The code correctly uses `compareTo` and `signum()`.

**Q12. What are records, and why use them here?**
A: Immutable data carriers with auto-generated constructor, accessors, `equals`/`hashCode`/`toString`. Used for every DTO and Kafka event.
Follow-up: "Can a record be a JPA entity?" → No. Entities need a no-arg constructor, mutability and proxying. That's why `OrderEntity` is a class.

**Q13. `Optional`: how is it used, and what's the misuse to avoid?**
A: Repositories return `Optional`; the code uses `orElseThrow()`, `ifPresent`, `flatMap` (the idempotency lookup).
Follow-up: "`Optional` as a field or parameter?" → Avoid it. It's meant for return types.

**Q14. How do `HashMap` and `ConcurrentHashMap` differ?**
A: A HashMap isn't thread-safe; concurrent writes can corrupt it. ConcurrentHashMap allows concurrent reads and fine-grained locked writes, and `computeIfAbsent` is atomic.
Ref: `MatchingEngineService.books`.
Follow-up: "Is `if (!map.containsKey(k)) map.put(k, v)` safe on a ConcurrentHashMap?" → No: check-then-act. Use `putIfAbsent`/`computeIfAbsent`.

**Q15. Why `ArrayDeque` over `LinkedList` for the price queue?**
A: A contiguous circular array: no node allocation, better cache locality, O(1) at both ends.
Follow-up: "Its weakness here?" → Removing from the middle (cancel) is O(k).

**Q16. Explain `equals`/`hashCode` for map keys like `UUID` and `BigDecimal`.**
A: The keys must have consistent equals/hashCode. `UUID` is fine. `BigDecimal` as a TreeMap key is compared with `compareTo`, so 100 and 100.00 are the **same** key. In a HashMap they'd be **different** keys.
Follow-up: "Risk in OrderBook?" → None, because it's a TreeMap. Switching to a HashMap for price levels would split equal prices.

**Q17. Checked vs. unchecked exceptions, and why that matters for `@Transactional`.**
A: Spring rolls back on unchecked exceptions by default, not checked ones. OrderFlow throws `IllegalArgumentException` (unchecked), so rollbacks happen.
Follow-up: → `@Transactional(rollbackFor = Exception.class)` handles checked ones.

**Q18. What's `synchronized` doing in `OrderBook`, and what does it cost?**
A: An intrinsic lock on the book instance; one thread at a time per book, plus happens-before visibility. It's uncontended in the normal case (one partition, one thread), so it's cheap.
Follow-up: "Alternative?" → `ReentrantLock` (tryLock, fairness), or one thread per symbol (actor model) with no lock at all.

## 3. OOP (6)

**Q19. Show encapsulation in the code.**
A: `BookOrder`: private fields; `remainingQuantity` changes only through `fill()`.
Follow-up: "Counter-example?" → JPA entities with public setters; `Wallet` allows `setAvailable(-5)`.

**Q20. What's an anemic domain model? Is OrderFlow one?**
A: Data classes with no behaviour, with all rules in services. Yes: `Wallet`, `OrderEntity`.
Follow-up: "Fix?" → `wallet.reserve(amount)` enforcing its own invariant.

**Q21. Where's polymorphism used?**
A: `PasswordEncoder` (BCrypt at runtime), `KafkaTemplate<String,Object>` sending different event types, repository proxies.
Follow-up: "Where should it be used but isn't?" → Order types (MatchPolicy).

**Q22. Abstraction vs. encapsulation?**
A: Abstraction hides **complexity** behind a simple interface (`JwtTokenService`). Encapsulation hides **state** and protects invariants (`BookOrder`).

**Q23. Composition vs. inheritance in this codebase?**
A: Almost entirely composition: services hold repositories and clients. The only inheritance is repository interfaces and one exception.
Follow-up: "When would you use inheritance?" → A true is-a relationship with a shared skeleton, e.g. a Template Method base consumer.

**Q24. Why is `DuplicateOrderException` a nested static class holding a response?**
A: To carry the original `OrderResponse` up to the controller. It works, but it's exceptions as control flow.
Follow-up: "Better?" → Return a result type such as `PlaceResult(order, created: boolean)` and map it to 201 vs 200.

## 4. SOLID (5)

**Q25. Does `OrderService` follow SRP?**
A: No. It does idempotency, validation, persistence, auditing, the remote wallet call and publishing.
Follow-up: "Split how?" → `OrderValidator` rules, `WalletClient`, `OrderEventPublisher`/outbox, `IdempotencyService`.

**Q26. Give an OCP violation and its fix.**
A: Order types are hard-coded in `OrderBook.crosses/add`. Fix: a `MatchPolicy` strategy per type (see `OrderMatchingLld`).

**Q27. Where is DIP done right, and where wrong?**
A: Right: `AuthService → PasswordEncoder`. Wrong: `OrderService → WebClient/KafkaTemplate`.
Follow-up: "Is DI the same as DIP?" → No. DI is the mechanism; DIP is the principle.

**Q28. ISP in Spring Data?**
A: `JpaRepository` exposes far more than needed. Extend `Repository<T,ID>` and declare only the methods you use.

**Q29. LSP example from the LLD code?**
A: Every `OrderState` can stand in for any other; terminal states keep the contract by refusing transitions consistently. A `RetryingSender` can replace any `NotificationSender`.

## 5. LLD (6)

**Q30. Design an order book.**
A: A TreeMap per side keyed by price → FIFO per level; an index from orderId; a match loop; rest or cancel the remainder.
Ref: `OrderBook`, `OrderMatchingLld`.
Follow-up: "Make cancel O(1)." → A LinkedHashMap or intrusive doubly linked list per level.

**Q31. Design order status tracking.**
A: The State pattern with legal transitions; `apply(event)` with eventId dedupe and sequence checks; history + listeners.
Ref: `OrderStatusLld`.

**Q32. Design inventory reservation that never oversells.**
A: available/reserved per SKU, locks per SKU taken in sorted order, all-or-nothing across SKUs, idempotent per order, explicit reservation states. That's OrderFlow's wallet.
Ref: `InventoryLld`, `WalletService`.

**Q33. Design a payment service.**
A: A `PaymentGateway` interface with adapters per provider, an idempotency key, retries only on retryable errors with the same key, states CREATED→CAPTURED/FAILED→REFUNDED.
Ref: `PaymentLld`.

**Q34. Design a notification system.**
A: Observer (event bus or Kafka), Strategy per channel, Decorator for retries, dedupe by eventId, user preferences, a dead letter on failure.
Ref: `NotificationLld`.

**Q35. Design a coupon engine.**
A: Specification rules + a Strategy for discounts + a Builder; pick the best coupon; cap at the subtotal; atomic redemption.
Ref: `CouponEngineLld`.

## 6. Design patterns (6)

**Q36. Which patterns does OrderFlow use?**
A: Framework-provided: singleton beans, repository, DI, builders (jjwt, TopicBuilder), Strategy (PasswordEncoder), Chain of Responsibility (filters), Proxy (@Transactional). Architectural: API gateway, database per service, pub-sub, idempotent consumer, DLQ, partial saga, Multiton (books per symbol).

**Q37. Is `KafkaTemplate` an example of the Template Method pattern?**
A: No. It's a helper class that takes callbacks. Template Method is an abstract class with a final skeleton and abstract steps.

**Q38. Strategy vs. State?**
A: Strategy: the client chooses an interchangeable algorithm. State: the object switches its own behaviour as its state changes, and the states know the transitions.

**Q39. Adapter vs. Facade vs. Decorator?**
A: Adapter converts an interface to the one you expect. Facade simplifies a subsystem (`JwtTokenService`). Decorator keeps the same interface and adds behaviour (`RetryingSender`).

**Q40. Where's Observer, and how does Kafka differ from GoF Observer?**
A: Kafka topics + listeners. Kafka is asynchronous, durable, ordered per partition and replayable; the publisher doesn't know its subscribers.

**Q41. Which pattern would fix the consumers' inconsistent idempotency?**
A: Template Method (`IdempotentEventHandler.handle` final: dedupe → process), or a composable `IdempotencyGuard`.
Follow-up: "`@Transactional` on a final method?" → CGLIB can't override it, so the annotation is ignored. Use `TransactionTemplate` or put the annotation on the caller.

## 7. Spring Boot (10)

**Q42. How does `@Transactional` work?**
A: Spring creates a proxy around the bean. The proxy begins a transaction before the method and commits or rolls back after it. Only calls coming **through the proxy** are intercepted.
Follow-up: "Self-invocation?" → `this.release()` from `releaseTerminalReservation` bypasses the proxy.

**Q43. Why does `deposit` update the DB without `save()`?**
A: The entity is managed within the persistence context; dirty checking flushes changes at commit.

**Q44. What does `save()` do with a pre-assigned UUID?**
A: `isNew()` is false (ID not null; a primitive `@Version` can't help), so it calls `merge()`: a SELECT, then a deferred INSERT.
Follow-up: "Fix?" → `Persistable<UUID>` or a generated ID.

**Q45. `open-in-view: false`: what is it and why?**
A: It closes the EntityManager when the service method finishes, so lazy loading can't happen during JSON rendering and connections are released early.

**Q46. `ddl-auto: validate` + Flyway: why?**
A: Flyway owns versioned migrations; Hibernate only checks that the entities match. `update` can silently change production tables.

**Q47. How does `@KafkaListener` deliver messages here?**
A: Auto-commit is off, `ack-mode: record` commits after each processed record, giving at-least-once delivery. JSON is deserialized with a default type per listener.
Follow-up: "Exactly-once?" → Kafka transactions for read-process-write, or idempotent consumers. The latter is more practical with databases.

**Q48. How are errors in Kafka consumers handled?**
A: Wallet: `DefaultErrorHandler` with `FixedBackOff(1000, 5)` → `DeadLetterPublishingRecoverer` to `trading-dead-letter`. The others use Spring's default handler.

**Q49. How does the gateway route requests?**
A: Spring Cloud Gateway routes like `Path=/orders/**` → `lb://order-service`, resolved through Eureka with client-side round-robin. Plus the default `RequestRateLimiter` filter.

**Q50. How is configuration externalized?**
A: `${ENV:default}` placeholders in `application.yml`, an optional Config Server import, environment variables from docker-compose.
Follow-up: "Problem?" → Most containers never receive `CONFIG_SERVER_URL` (#15).

**Q51. WebClient in a servlet app: is calling `.block()` okay?**
A: In Spring MVC, yes. Request threads are allowed to block; it's only forbidden on reactive event-loop threads. But there's no timeout, and the call happens inside a DB transaction.
Follow-up: → `RestClient` (Spring 6.1) is the simpler synchronous choice.

## 8. SQL and databases (10)

**Q52. How is double spending prevented?**
A: `SELECT … FOR UPDATE` on the wallet row serializes reservations; check `available ≥ amount`; a DB `CHECK` as the backstop.

**Q53. `@Version` and `FOR UPDATE` together: why both?**
A: Pessimistic locking prevents the conflict; `@Version` is a safety net for any unlocked update path. Hot wallet rows suit pessimistic locking.

**Q54. What's MySQL's default isolation level, and what does `FOR UPDATE` change?**
A: REPEATABLE READ. Plain SELECTs read a snapshot; `FOR UPDATE` reads the latest committed row and locks it (plus the gaps next to it).

**Q55. Describe a deadlock in OrderFlow.**
A: `applyTrade` locks buyer rows then seller rows; two opposite trades on different symbols lock the same rows in opposite order. MySQL kills one; the Kafka retry re-runs it.
Fix: lock in sorted key order.

**Q56. Is there an N+1 problem?**
A: Not the classic lazy-loading kind (no mapped relationships). There *is* one extra SELECT per insert from `merge()`, and no JDBC batching.

**Q57. Audit an index.**
A: `idx_orders_user_status` serves "open orders". History filters by user then sorts, so it needs `(user_id, created_at)`. `idx_wallets_user` is redundant with the unique `(user_id, asset)` index (leftmost prefix).

**Q58. Normalization trade-off in the wallet.**
A: The balance is stored **and** derivable from the ledger. That's deliberate denormalization for fast locked reads; reconciliation keeps them in agreement.

**Q59. Offset vs. keyset pagination?**
A: Offset reads and discards rows, and pages shift as data arrives. Keyset (`WHERE (created_at, id) < (?, ?)`) is constant-cost and stable.

**Q60. Write VWAP per symbol.**
A: `SELECT symbol, SUM(price*quantity)/SUM(quantity) FROM trades WHERE executed_at >= NOW() - INTERVAL 1 DAY GROUP BY symbol;`

**Q61. Why are UUIDs as `CHAR(36)` primary keys a performance concern?**
A: Bigger keys in every index, and random inserts into the clustered B+ tree cause page splits. Use UUIDv7 in `BINARY(16)`.

## 9. REST APIs (6)

**Q62. Which status codes are wrong?**
A: Create → should be 201; cancel → 202; not found → 404 (currently 400); insufficient funds → 409/422 (currently 500); unknown ticker → 404 (currently 200 with an empty body).

**Q63. How does order idempotency work, and what's missing?**
A: A unique (user, key) row; a replay returns the original. Missing: concurrency safety, comparing the request body, expiry.

**Q64. Is DELETE for cancel correct REST?**
A: It's acceptable. Some APIs use `POST /orders/{id}/cancel` because a cancel is an asynchronous *request* that can fail, not a removal of the resource.

**Q65. Why shouldn't `userId` be a request parameter?**
A: The client controls it, so it's an IDOR. Identity must come from the verified token.

**Q66. Versioning strategy?**
A: A URI prefix `/v1`, or a header or media type. Add fields in a backward-compatible way; deprecate before removing.

**Q67. How do you return validation errors?**
A: 400 with a field → message map (implemented). Better: RFC 7807 `ProblemDetail` with a `type`, `title`, `errors`.

## 10. Multithreading and concurrency (8)

**Q68. How does OrderFlow avoid locking in the engine?**
A: Partitioning: one symbol → one Kafka partition → one consumer thread. `synchronized` is a guard that's almost never contended.

**Q69. Why is `synchronized` still needed?**
A: Create and cancel are on different topics, so a symbol's create and cancel may be processed by two threads.

**Q70. Is `MarketDataService.onTrade` thread-safe?**
A: The individual operations are (ConcurrentHashMap, ConcurrentLinkedDeque). The trim loop isn't atomic but is harmless. Note that `size()` is O(n) on ConcurrentLinkedDeque.

**Q71. What's a race condition? Give one from the project.**
A: The outcome depends on timing. #3: whether settlement or release runs first decides whether money is correct.

**Q72. Check-then-act example and fix.**
A: `findByUserIdAndKey` then insert. Fix: let a unique constraint arbitrate with an immediate insert, or `putIfAbsent`/`computeIfAbsent` in memory.

**Q73. Explain happens-before for `synchronized` and `volatile`.**
A: Unlocking a monitor happens-before a later lock of the same monitor, so writes become visible. A `volatile` write happens-before subsequent reads of that variable.

**Q74. How would you test concurrency?**
A: A thread pool + `CountDownLatch` start gate, many iterations, assert the invariants (see `InventoryLld`: 50 threads, 1 winner). For DB races: Testcontainers + parallel requests.

**Q75. Deadlock prevention techniques?**
A: Global lock ordering, `tryLock` with a timeout, fewer and shorter locks, a single writer.

## 11. DSA (6)

**Q76. Order-book data structure and complexities?**
A: TreeMap (red-black tree) of ArrayDeques + HashMap index. Best price O(log P), fill O(1), insert O(log P), cancel O(log P + k).
Follow-up: "The README says best price is O(1). True?" → Not for TreeMap; `firstKey` walks down the tree.

**Q77. Why not a PriorityQueue?**
A: Removing an arbitrary element is O(n); lazy deletion adds complexity. LC 1801 works with heaps only because it has no cancels.

**Q78. Greedy in the project?**
A: Matching always takes the best price first. It's optimal by definition of price-time priority. Contrast coin change, where greedy fails (DSA P23).

**Q79. Sliding window max of trade prices?**
A: A monotonic deque, O(n) (P9).

**Q80. Convert ETH to USD given BTC-USD and ETH-BTC?**
A: A weighted graph + DFS that multiplies rates (P17). Arbitrage → negative cycle → Bellman-Ford.

**Q81. LRU cache for idempotency keys?**
A: HashMap + doubly linked list, O(1) get and put (P2).

## 12. System design (8)

**Q82. Design a stock exchange.**
A: Follow the 45-minute script in [SYSTEM_DESIGN.md §15](SYSTEM_DESIGN.md).

**Q83. Why Kafka here?**
A: Ordering per key, replay for recovery, and several independent consumer groups reading the same events.

**Q84. What's the dual-write problem, and the fix?**
A: Writing to the DB and Kafka separately can't be atomic. Fix: an outbox table written in the same transaction, published by a relay or CDC.

**Q85. Saga vs. 2PC?**
A: 2PC blocks, and Kafka can't take part in it. A saga is a sequence of local transactions with compensations; it's eventually consistent.

**Q86. Where is OrderFlow eventually consistent?**
A: Order status after a fill, balances after a trade, the ticker, cancel results.

**Q87. Make the engine highly available.**
A: Deterministic processing (IDs derived from the input), snapshots + replay, a hot standby, Kafka transactions or a leader lease against zombie publishers.

**Q88. How would you observe this system?**
A: Consumer lag, DLQ depth, place() latency split by dependency, reconciliation mismatches, Hikari pending connections; traces propagated through Kafka headers.

**Q89. Rate limiting in OrderFlow?**
A: A Redis token bucket at the gateway, 100/s with a burst of 200, keyed by user or IP. Improve with per-route limits (login!) and a conscious fail-open/fail-closed choice.

## 13. Scalability (4)

**Q90. Which services can scale horizontally today?**
A: The stateless ones (gateway, auth, wallet, trade, notification; order once #16 is fixed). Not the engine (authoritative in-memory state) or market-data (shared consumer group).

**Q91. A hot symbol overloads one engine thread. What now?**
A: First measure; one core handles a very high rate. Then optimize the hot path (long ticks, no allocation). You can't split one symbol's book across threads without losing ordering.

**Q92. How would you shard wallets?**
A: By user_id. A trade spans two users, so settle per leg, idempotently, and verify with reconciliation.

**Q93. Read replicas: what breaks?**
A: Read-your-writes. Route a user to the primary briefly after their writes, or use GTID waits.

## 14. Testing (6)

**Q94. What tests exist?**
A: `OrderBookTest` (4 unit tests) and one disabled Testcontainers skeleton.

**Q95. How would you unit-test `OrderService.place`?**
A: Mock the repositories, a `WalletClient` interface and a publisher (once extracted). Test the duplicate path, validation, a reserve failure → rollback/rejection, and that publish is called with the symbol key.

**Q96. Integration testing with MySQL and Kafka?**
A: Testcontainers (MySQL + Kafka), `@SpringBootTest`, real Flyway migrations, Awaitility for asynchronous assertions.

**Q97. A test that proves finding #10?**
A: Two identical requests released together through a latch; assert exactly one `order-created` message and one reservation. It should fail before the fix and pass after.

**Q98. Contract testing between services?**
A: Spring Cloud Contract or Pact for HTTP (order→wallet), and schema-registry compatibility rules for Kafka events.

**Q99. What should `OrderBookTest` also cover?**
A: Multi-level sweeps, cancelling an unknown order, cancelling the last order in a level, the market protection price, depth accuracy, sell-side symmetry.

## 15. Security (6)

**Q100. How are passwords stored?**
A: BCrypt with cost 12: salted and deliberately slow. Login reveals nothing about which part was wrong.

**Q101. JWT: what's in it, and the risks of HS256 with a shared secret?**
A: The `sub` is userId, plus a `role` claim and a 15-minute expiry. Every service holding the secret can **mint** tokens. RS256 + JWKS separates signing from verification.

**Q102. What's IDOR? Where is it here?**
A: Accessing others' resources by changing an ID. Every endpoint takes `userId` from the client.

**Q103. Why are refresh tokens stored as hashes?**
A: A DB leak doesn't expose usable tokens; SHA-256 is enough because the tokens are long and random (unlike passwords).

**Q104. What's wrong with the gateway's JWT filter (likely)?**
A: An unordered `WebFilter` runs after Spring Security's chain, so authorization is evaluated before the JWT is parsed. Fix: `addFilterAt(..., AUTHENTICATION)`. Verify with one curl.

**Q105. Internal endpoints exposed?**
A: `/wallet/release` is routable through the gateway, so a user can release their open order's funds. Fix: don't route `/internal/**`; mTLS between services.

## 16. Hiring-manager and behavioural (8)
For each, use **STAR** (Situation, Task, Action, Result). Fill in only real experiences.

**Q106. Why did you pick this project?**
A (template): "I wanted a backend project with real concurrency and consistency problems, not CRUD. A trading engine forces you to think about ordering, locking and money correctness."

**Q107. Tell me about a hard bug you investigated.**
A: Finding #3 or #10. Situation: a settlement path; Action: traced the Kafka topics and consumer groups and found the ordering gap; Result: a documented race with a fix design. **Only add "fixed it" once you have.**

**Q108. Tell me about a trade-off you'd make differently.**
A: Merge the order and wallet services into one module to make reservation + order creation one transaction, and keep the engine separate.

**Q109. How do you approach an unfamiliar codebase?**
A: Build and run it, find the entry points, trace one request end to end, map the data model, read the tests, then write it down (which is what `docs/` is).

**Q110. What did you learn?**
A: Ordering is only guaranteed per partition; JPA's `merge()` defers INSERTs; why exchanges are single-writer; reconciliation as a correctness tool.

**Q111. What's a weakness of this project?**
A: Name 2–3 limitations from §I, plus your plan. Showing awareness beats being defensive.

**Q112. How do you handle disagreement in design reviews?**
A (template): State the risk with evidence (e.g. a failing test), propose options with trade-offs, accept the decision, and document it.

**Q113. Where do you want to grow?**
A (template): Distributed systems and reliability: event-driven correctness, observability, performance. That ties back to the work you did here.
