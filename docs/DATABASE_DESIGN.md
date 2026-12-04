# Database and Backend Engineering in OrderFlow

Labels: **IMPLEMENTED** · **PARTIALLY IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED**.
Statements about MySQL/InnoDB behaviour follow MySQL 8.x defaults (InnoDB, REPEATABLE READ). Nothing in this document was run against a database: MySQL and Docker aren't installed on the machine where it was written. Items marked *(verify)* are reasoned from InnoDB's documented locking rules and should be confirmed with two `mysql` sessions.

- **Part 1** – concepts mapped to the real schema and code
- **Part 2** – the seven failure scenarios
- **Part 3** – fix designs for the critical findings
- **Part 4** – SQL practice on this schema

---

# Part 1 — Concepts, mapped to OrderFlow

## 1.1 Database design: four databases, one per service (IMPLEMENTED)

```mermaid
erDiagram
    %% authdb
    users { char36 id PK; varchar320 email UK; varchar255 password_hash; varchar32 role; boolean enabled; timestamp6 created_at }
    roles { varchar32 name PK; timestamp6 created_at }
    refresh_tokens { char36 id PK; char36 user_id FK; varchar128 token_hash UK; timestamp6 expires_at; timestamp6 revoked_at }
    users ||--o{ refresh_tokens : "fk_refresh_tokens_user"

    %% orderdb
    orders { char36 id PK; char36 user_id; varchar24 symbol; varchar8 side; varchar8 type; decimal quantity; decimal price; decimal filled_quantity; varchar24 status; timestamp6 created_at; timestamp6 updated_at }
    order_events { char36 id PK; char36 order_id FK; varchar24 status; varchar512 reason; timestamp6 created_at }
    idempotency_keys { char36 id PK; char36 user_id; varchar120 idempotency_key; char36 order_id FK; timestamp6 created_at }
    orders ||--o{ order_events : "fk_order_events_order"
    orders ||--|| idempotency_keys : "fk_idempotency_order"

    %% walletdb
    wallets { char36 id PK; char36 user_id; varchar16 asset; decimal available; decimal reserved; bigint version; timestamp6 updated_at }
    wallet_transactions { char36 id PK; char36 user_id; varchar16 asset; decimal available_delta; decimal reserved_delta; varchar80 reason; char36 reference_id; timestamp6 created_at }
    balance_reservations { char36 id PK; char36 user_id; char36 order_id UK; varchar16 asset; decimal amount; varchar24 status; timestamp6 created_at }

    %% tradedb
    trades { char36 id PK; varchar24 symbol; char36 buy_order_id; char36 sell_order_id; char36 buyer_user_id; char36 seller_user_id; decimal quantity; decimal price; timestamp6 executed_at }
```
Real foreign keys exist **only inside one database** (3 of them). Everything else, such as `wallets.user_id → users.id` or `balance_reservations.order_id → orders.id`, is a **logical** reference that lives in a different database. The database can't enforce those. Only events and reconciliation can (Part 2, scenario 5).

**Column-type decisions and their trade-offs**

| Decision | Why | Cost / risk |
|---|---|---|
| `DECIMAL(38,18)` + Java `BigDecimal` for money and quantity | Exact decimal arithmetic. `0.1 + 0.2` is exactly `0.3`. Never use `double` for money. | 17 bytes per value; slower than `BIGINT` |
| `CHAR(36)` for UUIDs (`preferred_uuid_jdbc_type: CHAR`) | Readable in SQL tools (README §3) | 36 bytes vs 16 for `BINARY(16)`. **Random UUIDv4 primary keys insert in random B+ tree positions**, which causes page splits and a fragmented clustered index. PROPOSED: UUIDv7 (time-ordered) in `BINARY(16)`. |
| `VARCHAR` + `@Enumerated(STRING)` for side, type, status | Readable, and safe when enum constants are reordered | A little larger than `TINYINT`. Still right: `ORDINAL` breaks silently if someone reorders the enum. |
| `TIMESTAMP(6)` for `Instant` | Microsecond precision, stored in UTC | **MySQL `TIMESTAMP` ends at 2038-01-19.** PROPOSED: `DATETIME(6)` with UTC enforced by the app. |
| `CHECK (available >= 0 AND reserved >= 0)` on `wallets` | Last line of defence against negative balances (MySQL ≥ 8.0.16 enforces CHECK) | Errors surface late, at flush/commit, as a constraint violation |

**Schema ownership (IMPLEMENTED, good practice).** Flyway creates the schema (`V1__*.sql`), and Hibernate only `validate`s it. The `@Index`/`@Table(indexes=…)` annotations in the entities are **ignored** under `validate`. They're documentation only, and some don't match the SQL. For example, the entity says `symbol,executedAt` while the migration has `executed_at desc`. The `.sql` file is the source of truth.

## 1.2 Normalization

**Simple idea.** Store each fact once, so it can't disagree with itself.
- **1NF**: atomic columns. **2NF**: no column depends on only part of a composite key. **3NF**: no column depends on another non-key column.

| Table / design | Normal form | Comment |
|---|---|---|
| `orders`, `order_events`, `idempotency_keys` | 3NF ✅ | `order_events` is history; `orders.status` is the current state (a deliberate copy for fast reads) |
| `users.role VARCHAR` while a `roles` table exists | ⚠️ | `roles` is seeded but nothing references it, and there's no FK. Either add `fk_users_role` or drop `roles`. |
| `orders.symbol` = `"BTC-USD"`; base and quote assets parsed with `split("-")` in two services | ⚠️ | No `symbols`/`assets` reference table. **Any well-formed symbol is accepted**, e.g. `FOO-BAR`; the request fails later at the wallet. PROPOSED: a `symbols(symbol PK, base_asset, quote_asset, tick_size, lot_size, status)` table. |
| `wallets.available/reserved` **plus** `wallet_transactions` ledger | Deliberate **denormalization** | The balance is derivable as `SUM(deltas)`. It's stored for O(1) reads under lock. Risk: drift between the two, so you need a reconciliation query (§2.5). |
| `trades.buyer_user_id/seller_user_id` | Denormalized copy of data from orders in another DB | Justified: the trade DB can answer "my trades" without calling order-service |

**Interview line:** "I normalize within a service and denormalize across services on purpose, because a cross-database join isn't possible. The price is reconciliation."

## 1.3 SQL queries and joins actually issued

**There are zero joins in the application.** No `@OneToMany`/`@ManyToOne` mappings exist; every query hits one table. Every query that runs:

| Repository method | SQL shape |
|---|---|
| `OrderRepository.findByUserIdAndStatusIn` | `select … from orders where user_id=? and status in (?,?)` |
| `OrderRepository.findByUserIdOrderByCreatedAtDesc` | `select … from orders where user_id=? order by created_at desc` |
| `IdempotencyKeyRepository.findByUserIdAndKey` | `select … from idempotency_keys where user_id=? and idempotency_key=?` |
| `WalletRepository.lockByUserIdAndAsset` | `select … from wallets where user_id=? and asset=? for update` |
| `WalletRepository.findByUserId` | `select … from wallets where user_id=?` |
| `BalanceReservationRepository.findByOrderId` | `select … from balance_reservations where order_id=?` |
| `TradeRepository.findTop100BySymbolOrderByExecutedAtDesc` | `select … from trades where symbol=? order by executed_at desc limit 100` |
| `TradeRepository.findByBuyerUserIdOrSellerUserIdOrderByExecutedAtDesc` | `select … from trades where buyer_user_id=? or seller_user_id=? order by executed_at desc` |
| `UserAccountRepository.findByEmail` | `select … from users where email=?` |
| every `save()` on a new entity | `select … where id=?` (merge check), then `insert` at flush |

The two-step idempotent lookup in `OrderService.place` (`findByUserIdAndKey` then `findById(orderId)`) is a natural **join**:
```sql
select o.* from idempotency_keys k join orders o on o.id = k.order_id
where k.user_id = ? and k.idempotency_key = ?;
```
Practice joins on this schema are in Part 4.

## 1.4 Indexes: an audit

**Simple idea.** An index is a sorted copy of some columns, plus a pointer to the row, like a book's index. In InnoDB it's a B+ tree. A **composite index (a, b)** helps queries that filter on `a`, or on `a` and `b` together (the **leftmost-prefix rule**), but not on `b` alone.

| Index (from migrations) | Used by | Verdict |
|---|---|---|
| `orders` PK `id` | `findById` | ✅ |
| `idx_orders_user_status (user_id, status)` | `findByUserIdAndStatusIn` | ✅ exact fit |
| same index | `findByUserIdOrderByCreatedAtDesc` | ⚠️ Finds the rows by `user_id`, but must **sort** (filesort). PROPOSED: `(user_id, created_at)` |
| `idx_orders_symbol_status (symbol, status)` | **no query** | ❌ Costs write time, has no reader. Keep it only for future admin or ops queries. |
| `idx_order_events_order (order_id, created_at)` | FK + "events of an order in time order" | ✅ |
| `uk_idempotency_user_key (user_id, idempotency_key)` | `findByUserIdAndKey` + **correctness** (stops duplicate keys) | ✅ critical |
| `wallets` `uk_wallet_user_asset (user_id, asset)` | `lockByUserIdAndAsset`, and also `findByUserId` (leftmost prefix) | ✅ |
| `idx_wallets_user (user_id)` | — | ❌ **Redundant**: the unique index already starts with `user_id` |
| `balance_reservations.order_id … unique` + `idx_reservation_order (order_id)` | `findByOrderId` | ❌ **Duplicate index.** The `unique` already created one. |
| `idx_wallet_tx_user (user_id, created_at desc)` | no API reads the ledger yet | Fine for a future statement API |
| `trades` `idx_trades_symbol_time (symbol, executed_at desc)` | `findTop100BySymbol…` | ✅ Perfect: seek the symbol, read 100 already-sorted entries, no sort |
| `idx_trades_buyer`, `idx_trades_seller` | `buyer=? OR seller=?` | ⚠️ MySQL may use `index_merge` (union) or fall back to a full scan, then sort. PROPOSED rewrite below. |
| `users.email` unique | `findByEmail` | ✅ |
| `refresh_tokens.token_hash` unique + `idx_refresh_tokens_user` | nothing reads them yet (no refresh endpoint) | ok |

**Rewrite for the OR query** (each branch uses its own index, and both pre-sorted branches can be merged):
```sql
(select * from trades where buyer_user_id  = ? order by executed_at desc limit 50)
union all
(select * from trades where seller_user_id = ? order by executed_at desc limit 50)
order by executed_at desc limit 50;
-- with indexes (buyer_user_id, executed_at) and (seller_user_id, executed_at)
```
(A self-trade can't appear twice, because the engine blocks self-trades.)

**How to verify any of this:** `EXPLAIN select …` and check the `key`, `rows` and `Extra` columns. `Using filesort` means a sort; `Using index` means a covering index.

## 1.5 Transactions and ACID, in OrderFlow terms

**Analogy.** An ATM transfer. Money must leave one account **and** arrive in the other, or neither happens.

| Property | Meaning | Where OrderFlow gets it (IMPLEMENTED) | Where it doesn't |
|---|---|---|---|
| **Atomicity** | All or nothing | `WalletService.reserve`: the wallet update, reservation insert and audit insert commit together | Across services: wallet commit + Kafka send + order commit are three separate actions (finding #2) |
| **Consistency** | Constraints always hold | `CHECK` (non-negative), unique keys, NOT NULL, FKs within a DB | Cross-DB references; `consumeReservation` ignores `RESERVED` status |
| **Isolation** | Concurrent transactions don't see each other's half-done work | `SELECT … FOR UPDATE` on wallet rows; REPEATABLE READ | Plain `findByOrderId` checks aren't locked (the unique key catches races) |
| **Durability** | Committed means it survives a crash | InnoDB redo log, flushed on commit (`innodb_flush_log_at_trx_commit=1` default) | Kafka `acks: all` + `enable.idempotence` on order and engine producers (IMPLEMENTED); wallet's producer uses defaults |

**How Spring decides the transaction boundaries** (full detail in Phase 2 §10): `@Transactional` → a proxy → default `REQUIRED` propagation → rollback on `RuntimeException` and `Error`, **not** on checked exceptions unless you add `rollbackFor`. All OrderFlow business errors are unchecked `IllegalArgumentException`, so rollback works.

## 1.6 Isolation levels

**Analogy.** How much of other people's unfinished paperwork can you see on the shared desk?

| Level | Dirty read | Non-repeatable read | Phantom | Notes |
|---|---|---|---|---|
| READ UNCOMMITTED | possible | possible | possible | Almost never used |
| READ COMMITTED | — | possible | possible | Default in PostgreSQL and Oracle. Each statement sees the latest committed data. |
| **REPEATABLE READ** | — | — | prevented by InnoDB for most cases | **MySQL default, and what OrderFlow runs on** (nothing overrides it) |
| SERIALIZABLE | — | — | — | InnoDB turns plain SELECTs into shared-lock reads; many deadlocks and timeouts |

**InnoDB detail that matters here: there are two kinds of reads.**
1. **Plain `SELECT`** = a *consistent snapshot* (MVCC). It sees the database as it was at the transaction's first read and **takes no locks**. Example: `reservations.findByOrderId(...)` in `WalletService.reserve`.
2. **Locking read** (`SELECT … FOR UPDATE`) = reads the **latest committed** row and **locks** it (and, in REPEATABLE READ, the gaps next to it: "next-key locks"). Example: `WalletRepository.lockByUserIdAndAsset`.

**The lost-update anomaly, shown on `wallets`:**
```
-- WITHOUT FOR UPDATE (hypothetical)          -- WITH FOR UPDATE (what OrderFlow does)
T1: read available = 100                      T1: SELECT … FOR UPDATE   (row locked)
T2: read available = 100                      T2: SELECT … FOR UPDATE   (waits)
T1: write 100 - 80 = 20, commit               T1: 100 - 80 = 20, commit (unlock)
T2: write 100 - 50 = 50, commit   <- lost!    T2: reads 20, 20 < 50 -> "insufficient funds"
```
`@Version` alone would also catch this: T2's `UPDATE … WHERE version = 7` would match 0 rows, and Hibernate would throw `OptimisticLockException`.

**If you switched to READ COMMITTED:** the row locks from `FOR UPDATE` still work, so the wallet stays correct. Gap locks mostly disappear, which changes the `lockOrCreate` race in §1.8 from a *deadlock* into a *duplicate-key error*. Both are still failures without a retry.

## 1.7 Optimistic vs. pessimistic locking

| | Pessimistic | Optimistic |
|---|---|---|
| Idea | Lock first, then work ("reserve the meeting room") | Work, then check nobody changed it ("edit a wiki page; save fails on conflict") |
| Mechanism | `SELECT … FOR UPDATE` | `@Version` column; `UPDATE … WHERE id=? AND version=?` |
| Under high contention | Waiting, but no wasted work | Many retries |
| Under low contention | Lock overhead for nothing | Almost free |
| Risk | Deadlocks, lock-wait timeouts (`innodb_lock_wait_timeout` = 50 s default) | Retry storms; needs retry logic |

**OrderFlow uses BOTH on `Wallet` (IMPLEMENTED).** The `@Lock(PESSIMISTIC_WRITE)` query serializes access, so the `@Version` check essentially never fails. It's a safety net for any future code path that updates a wallet without locking it. Every update also increments `version`.

**Why pessimistic is the right choice for wallets:** a market maker's USD wallet is a **hot row** touched by every one of their trades. Optimistic locking there would mean constant retries.
**Where optimistic would fit:** `OrderEntity` (rarely contended) has **no `@Version` today**. See scenario 7.

## 1.8 Deadlocks

**Analogy.** Two cars at a narrow bridge, each waiting for the other to reverse. The database picks a victim and rolls it back (InnoDB deadlock detection, on by default, MySQL error 1213; Spring translates it to `CannotAcquireLockException`).

**Deadlock 1: lock ordering in `WalletService.applyTrade`** (reasoned from code)
```
Trade X (BTC-USD): A buys from B  -> locks (A,USD) (A,BTC) (B,BTC) (B,USD)
Trade Y (ETH-USD): B buys from A  -> locks (B,USD) (B,ETH) (A,ETH) (A,USD)
X holds (A,USD) and waits for (B,USD); Y holds (B,USD) and waits for (A,USD)  -> cycle
```
These two trades are on different symbols, so they're in different partitions and processed by **different threads** at the same time. That's what makes this deadlock possible.
**What happens today:** MySQL rolls one back. The wallet's `DefaultErrorHandler` retries it (5 attempts, 1 s apart), so it **self-heals**. That's accidental resilience.
**Fix (PROPOSED):** lock all four `(userId, asset)` keys in sorted order (as in [InventoryLld.java](lld/InventoryLld.java)), or lock them with one query: `… WHERE (user_id, asset) IN (…) ORDER BY user_id, asset FOR UPDATE`.

**Deadlock 2: `lockOrCreate` when the wallet doesn't exist yet** *(verify)*
```
T1: SELECT … WHERE user_id=U AND asset='BTC' FOR UPDATE   -> no row: InnoDB takes a GAP lock
T2: same SELECT                                            -> gap locks are compatible: also granted
T1: INSERT (U,'BTC')  -> needs an insert-intention lock, blocked by T2's gap lock
T2: INSERT (U,'BTC')  -> blocked by T1's gap lock  -> deadlock, one rolled back
```
This happens on a user's **first** deposit of an asset when two requests arrive together, or in `applyTrade` when two trades credit a buyer's not-yet-existing BTC wallet. *Correction to Phase 3 §2.1:* there I said the second request hits the unique key. Under REPEATABLE READ the more likely outcome is a deadlock. Either way the HTTP caller gets a 500.
**Fix (PROPOSED):** `INSERT … ON DUPLICATE KEY UPDATE id = id` (an upsert that creates the row if missing), **then** `SELECT … FOR UPDATE`. Or create all wallets at registration.

**General rules:** lock in a consistent order · keep transactions short (OrderFlow's `place()` holds a connection during an HTTP call) · touch hot rows last · **retry deadlock victims**.

## 1.9 The N+1 query problem

**Simple idea.** Load a list with 1 query, then run 1 more query per item: N+1 round trips instead of 1 or 2.

**Classic N+1 (from lazy relationships): NOT PRESENT.** OrderFlow maps no entity relationships, so nothing lazy-loads. It *would* appear if someone added:
```java
@OneToMany(mappedBy = "order") List<OrderEventEntity> events;   // then in history(): order.getEvents() per order -> N+1
```
Fixes: `JOIN FETCH` in JPQL, `@EntityGraph(attributePaths = "events")`, or `hibernate.default_batch_fetch_size` (loads children with `IN (…)` batches).

**N+1-style write overhead: PRESENT.** Because IDs are pre-assigned (Phase 3 §0), every `save()` of a new entity first runs a `SELECT … WHERE id=?`:
| Method | Extra SELECTs per call |
|---|---|
| `OrderService.place` | 3 (order, event, idempotency key) |
| `OrderService.applyStatus` | 1 (event) |
| `WalletService.applyTrade` | 4 (audit rows) + any new wallets |
| `AuthService.register` | 2 |

There's also no JDBC batching (`hibernate.jdbc.batch_size` unset), so the 4 audit INSERTs go as 4 round trips.
**Fix (PROPOSED):** implement `Persistable<UUID>` (`isNew()` returns true until persisted), and set `spring.jpa.properties.hibernate.jdbc.batch_size=50` plus `order_inserts=true`.

## 1.10 Connection pooling

**Analogy.** A taxi stand with 10 taxis. Opening a database connection (TCP + TLS + auth) is slow, so connections are reused.
**OrderFlow: IMPLEMENTED by default, not configured.** Spring Boot uses **HikariCP** with `maximumPoolSize = 10` and `connectionTimeout = 30 s` per service.

**The specific risk in OrderFlow:** `OrderService.place` keeps its transaction, and therefore its pooled connection, open while it **blocks on an HTTP call** to the wallet, and `WebClient` has no timeout. If the wallet slows to 3 s per call, 10 concurrent orders take every connection. Order 11 waits up to 30 s, then fails. Even `GET /orders/open` stalls, because it needs a connection too.
**Fixes (PROPOSED):**
1. Don't do remote calls inside a DB transaction (Part 3 restructures `place`).
2. `.timeout(Duration.ofSeconds(2))` on the WebClient call.
3. Size the pool deliberately. HikariCP's guidance: start near `connections = (cores × 2) + effective_spindles` and load-test. **Bigger isn't better**: the DB has its own limits, and 4 services × N instances × pool size must fit under MySQL's `max_connections`.
4. Expose the `hikaricp_connections_*` metrics. They're already scrapeable via `/actuator/prometheus`, but no dashboard panel uses them.

## 1.11 Pagination: NOT IMPLEMENTED anywhere

The lists that grow without bound: `/orders/history`, `/trades/user/{id}`, `/wallet/{userId}` (small).

| Approach | SQL | Pros | Cons |
|---|---|---|---|
| **Offset** (`Pageable`) | `… order by created_at desc limit 20 offset 10000` | Easy, Spring Data built-in, page numbers | The DB still reads and throws away 10,000 rows; rows shift when new ones arrive (duplicates or skips) |
| **Keyset / cursor** | `… where (created_at, id) < (?, ?) order by created_at desc, id desc limit 20` | Constant cost at any depth; stable under inserts | No "jump to page 57"; needs a unique tie-breaker (`id`) |

**Recommendation:** keyset pagination for trade and order history (infinite-scroll style), with an index on `(user_id, created_at, id)`.
```java
// PROPOSED
@Query("select o from OrderEntity o where o.userId = :u and (o.createdAt < :t or (o.createdAt = :t and o.id < :id)) order by o.createdAt desc, o.id desc")
List<OrderEntity> historyPage(UUID u, Instant t, UUID id, Limit limit);   // Spring Data 3.2+ Limit
```

## 1.12 Caching

**What exists:**
- `market-data-service` keeps tickers, depth and recent trades **in JVM memory** (`ConcurrentHashMap`). It acts as a **materialized read model** fed by events, not a cache of a database. IMPLEMENTED.
- **Redis** is used **only** for gateway rate limiting. IMPLEMENTED.
- No `@Cacheable`, and no Redis caching of data. NOT IMPLEMENTED.

**What to cache, and what never to cache (PROPOSED):**
| Data | Cache? | Why |
|---|---|---|
| Symbol reference data (tick size, assets) | ✅ long TTL | Rarely changes, read on every order |
| Market depth and ticker | ✅ Redis, updated by events | Many readers, one writer; shared across multiple market-data instances |
| Trade history pages | ⚠️ short TTL | Immutable once written, so safe; but cache by cursor, not offset |
| **Wallet balance used to approve a reservation** | ❌ **Never** | Must be the locked, latest value. A stale cache = double spending. |
| Balance **shown** in the UI | ⚠️ maybe, a few seconds | Display only; the reservation path still locks the row |

**Patterns:** cache-aside (read: cache → miss → DB → fill; write: DB → **delete** the key) · write-through · TTL + jitter to avoid many keys expiring together · protect against stampedes with a single-flight lock.

## 1.13 Database performance summary

| Issue | Impact | Fix (PROPOSED) |
|---|---|---|
| Random UUIDv4 primary keys in CHAR(36) | Larger indexes, page splits on insert | UUIDv7 in BINARY(16) |
| Extra SELECT before every insert | +1 round trip per new entity | `Persistable.isNew()` |
| No JDBC batching | One round trip per INSERT | `hibernate.jdbc.batch_size` |
| HTTP call inside a transaction | Pool exhaustion | Restructure (Part 3) |
| Missing `(user_id, created_at)` index; OR query on trades | Filesorts, scans | Indexes + UNION ALL |
| Redundant indexes (2) and an unused one (1) | Slower writes | Drop them |
| No pagination | Unbounded responses | Keyset pagination |
| `open-in-view: false` | ✅ Already good: connections released early, no lazy-loading surprises during JSON serialization | — |

---

# Part 2 — Seven failure scenarios

For each one: **what OrderFlow does today** (traced from code), and **what production-grade looks like**.

## Scenario 1: Two users order the last available unit at the same time

**In OrderFlow terms** there are two versions of "the last unit".

**(a) The last BTC resting on the book.** Ask: 1 BTC @ 65,000. Buyers X and Y both send BUY 1 @ 65,000.
- **Today (IMPLEMENTED, correct):** both commands go to the same Kafka partition (key `BTC-USD`), so they're processed **one after the other** by one thread, and `OrderBook.add` is `synchronized` anyway. Whoever's message is first in the partition gets the trade. The other's order rests as a NEW bid, or is cancelled if it was a MARKET order. No double sale is possible. This is the **single-writer principle**.
- Note: "first" means first **into Kafka**, not first to click. Fairness is defined by the sequencer (the partition order). Real exchanges work the same way.

**(b) The last dollars in one user's wallet.** A user with 1,000 USD sends two BUY orders of 800 at once.
- **Today (IMPLEMENTED for data, wrong for the response):** both `reserve` calls do `SELECT … FOR UPDATE` on the same wallet row, so the second waits, sees 200 left, and fails with "insufficient funds". **No overspend.** But order-service doesn't handle `WebClientResponseException`, so the user gets a **500** instead of a 400/409.

**Production-grade:** exactly this design (a row lock or atomic conditional update, plus a single writer per book), plus a clear `409 INSUFFICIENT_FUNDS` error. The e-commerce version is tested in [InventoryLld.java](lld/InventoryLld.java): 50 threads, 1 unit, 1 winner.

## Scenario 2: Payment succeeds but order creation fails

**OrderFlow's version:** the wallet **reserve** succeeds (committed in walletdb), then the order transaction fails to commit.
- **Today (NOT HANDLED):** the order rows roll back, but the reservation stays **RESERVED forever** for an order ID that doesn't exist. The user's funds are locked and nothing releases them: `release` is only triggered by engine status events, and the engine may or may not have the order (finding #2). If the Kafka message already went out, the engine may even trade a "phantom" order.

**Production-grade options:**
1. **Order the steps so failure is recoverable** (Part 3, fix A): persist the order as `PENDING` first, then reserve **with an idempotent call**, then mark it `ACCEPTED` and write an outbox row **in one local transaction**.
2. **Compensation (saga):** if a later step fails, call `release(orderId)`. The endpoint exists; nobody calls it.
3. **Reconciliation sweeper (safety net):** every minute, find `RESERVED` reservations older than N minutes whose order isn't `NEW`/`PARTIALLY_FILLED` in orderdb, and release them.

**E-commerce version (card charged, order not created):** the payment has an idempotency key tied to a **pre-created** order ID. Retry the order creation, or **auto-refund** after a timeout. Never leave money captured without an order. Reconcile daily against the provider's settlement report.

## Scenario 3: The API request is submitted twice

| Case | Today | Label |
|---|---|---|
| **Sequential** retry (same `idempotencyKey`) | `findByUserIdAndKey` finds it → `DuplicateOrderException` → **200 with the original order** | IMPLEMENTED ✅ |
| Retry with the same key but a **different body** | Original order returned silently; the new body is ignored | PARTIALLY: should be 422/409 |
| **Concurrent** duplicates | Both pass the check → both reserve funds and both send to Kafka → one commit fails on the unique key → **a phantom order trades** (finding #10) | ❌ |
| `cancel` twice | Two cancel commands; the second finds nothing in the engine | Harmless |
| `deposit` twice | **Two deposits.** No idempotency on wallet endpoints. | ❌ (in a real system, deposits come from a payment webhook with an ID) |

**Production-grade, the "claim the key first" pattern (Part 3, fix A):** INSERT the idempotency row **immediately** (`saveAndFlush`/`persist`, so the unique index acts as a lock) in its own short transaction, with `status=IN_PROGRESS` and a `request_hash`.
- If the INSERT hits the duplicate key: load the row. If `COMPLETED`, return the stored response. If `IN_PROGRESS`, return `409 Conflict` (or wait briefly). If the `request_hash` differs, return `422`.
- Also: expire keys after ~24 h, and scope them per user (OrderFlow already does that).

## Scenario 4: An order is cancelled after it was paid for or filled

**OrderFlow's version:** the user cancels an order that has already traded, fully or partly.
| Case | Today |
|---|---|
| Fully FILLED, then cancel | `OrderService.cancel` **doesn't check status** → sends the command → the engine's `orderIndex` lookup misses → nothing happens → the user got **200** but nothing was cancelled, and nobody tells them | 
| PARTIALLY_FILLED, then cancel | Engine removes the remainder → CANCELLED event with `filledQuantity > 0` → wallet releases the **unconsumed** reservation (correct, *if* settlement ran first; see finding #3). The filled part **stands**: trades are final. |
| Cancel racing with a fill | Whichever reaches the engine's partition first wins. Correct by the single-writer design; the API response just doesn't know yet. |

**Production-grade:**
- Return **`202 Accepted`** with the cancel request. The final outcome arrives as an event or a status poll.
- Reject a cancel on terminal orders right away with `409 ORDER_NOT_CANCELLABLE` (a cheap pre-check on `orders.status`, accepting that it can be stale).
- Add a `PENDING_CANCEL` state ([OrderStatusLld](lld/OrderStatusLld.java)), and have the engine emit `CANCEL_REJECTED` when there's nothing to cancel, so the client always gets an answer.

**E-commerce version (cancel after payment):** cancellation is a **saga**: cancel the order → release inventory → **refund** (idempotent, refund key = orderId) → notify. If already shipped, switch to the returns flow. Each step must be retryable and idempotent.

## Scenario 5: Inventory (wallet balances) becomes inconsistent

**How OrderFlow's balances can drift today:**
| Cause | Finding |
|---|---|
| Settlement and release processed in the wrong order | #3 |
| Concurrent duplicate order → phantom order settled | #10 |
| User calls `/wallet/release/{orderId}` through the gateway | #11 |
| Engine restart loses resting orders → reservations never released | #5 |
| Settlement goes to the DLQ (underflow, deadlock after 5 retries) and nobody replays it | #6, #8 |

**Invariants that should always hold, as reconciliation SQL (PROPOSED, run on walletdb):**
```sql
-- I1. Reserved balance = sum of still-open reservations
--     (applyTrade lowers both by the same amount; release lowers wallet.reserved by the reservation's
--      remaining amount and flips it to RELEASED, which drops it out of this sum)
select w.user_id, w.asset, w.reserved, coalesce(sum(r.amount), 0) as open_reservations
from wallets w
left join balance_reservations r
       on r.user_id = w.user_id and r.asset = w.asset and r.status = 'RESERVED'
group by w.id, w.user_id, w.asset, w.reserved
having w.reserved <> coalesce(sum(r.amount), 0);

-- I2. Stored balance = sum of ledger deltas (every balance change writes an audit row)
select w.user_id, w.asset, w.available, w.reserved,
       sum(t.available_delta) as ledger_available, sum(t.reserved_delta) as ledger_reserved
from wallets w
join wallet_transactions t on t.user_id = w.user_id and t.asset = w.asset
group by w.id, w.user_id, w.asset, w.available, w.reserved
having w.available <> sum(t.available_delta) or w.reserved <> sum(t.reserved_delta);

-- I3. Conservation: per asset, everything that exists came in by DEPOSIT and left by WITHDRAW
select asset,
       sum(available + reserved) as total_held,
       (select coalesce(sum(available_delta), 0) from wallet_transactions t
         where t.asset = w.asset and t.reason in ('DEPOSIT', 'WITHDRAW')) as net_external
from wallets w
group by asset
having total_held <> net_external;
```
I checked I2 and I3 against the code: every balance-changing path writes a matching audit row (deposit, withdraw, reserve, release, and four rows per trade), and every trade's deltas sum to zero per asset. So these queries are valid today.

**Production-grade:**
- **Prevent:** single writer per account where possible, idempotent consumers, the outbox, correct event ordering (Part 3).
- **Detect:** run I1–I3 on a schedule; alert on any row. Track DLQ depth as a metric with an alert.
- **Repair:** never `UPDATE` history. Write a **compensating ledger entry** (`reason = 'ADJUSTMENT'`, with a reference to the incident) so the audit trail stays complete.

## Scenario 6: A database transaction fails halfway through

**Inside one service (IMPLEMENTED, works):** e.g. `applyTrade` updated the buyer's wallets, then `lockExisting(seller, BTC)` throws. Spring sees the `RuntimeException` and rolls back the **whole** transaction, buyer changes included. Atomicity holds.

**The real problem is side effects that aren't in the transaction:**
| Inside `OrderService.place`'s DB transaction | Rolled back on failure? |
|---|---|
| `orders`, `order_events`, `idempotency_keys` inserts | ✅ yes |
| HTTP `POST /wallet/reserve` (already committed in walletdb) | ❌ no |
| `kafkaTemplate.send(order-created)` (already sent) | ❌ no |

The same applies to consumers: if `applyTrade` fails five times it goes to the DLQ, while trade-service has already stored the trade. Two services disagree.

**Gotchas worth saying in an interview:**
- Checked exceptions don't roll back by default (`@Transactional(rollbackFor = Exception.class)` changes that).
- Catching an exception **inside** a `@Transactional` method and continuing means no rollback; the half-done work commits.
- Self-invocation skips the proxy (Phase 2 §10).
- A failure **at commit** (deferred constraint, deadlock victim) happens after your method's last line. Code after the call must not assume success.

**Production-grade:**
1. Keep external side effects **out** of the transaction. Record the *intent* in the same transaction (an **outbox** row), and let a separate process perform it.
2. Make every downstream step **idempotent**, so retrying it is safe.
3. Use a DLQ **with** alerting, a replay tool, and a runbook.
4. Use a saga with compensations for multi-service flows.

## Scenario 7: Multiple requests update the same order

**Who writes to an `orders` row today?** Only `OrderService.applyStatus`, which is driven by the `order-status-updated` consumer. All status events for a symbol go to one partition, and each partition is consumed by one thread (consumer concurrency defaults to 1). So **one writer per order, in order**. `cancel()` doesn't write to the row. → no concurrent writers by design (IMPLEMENTED, single writer).

**Where it would break:**
- Add an "amend order" API (change price or quantity) that updates the row while `applyStatus` also updates it → **lost update**, because `OrderEntity` has **no `@Version`**.
- Scale order-service to several instances → still safe for the consumer (Kafka assigns each partition to one instance), **but** HTTP-driven writes from any instance would race with it.
- Status events redelivered or out of order → `applyStatus` blindly overwrites (e.g. a stale PARTIALLY_FILLED after FILLED).

**Production-grade (PROPOSED):**
```sql
-- conditional, idempotent, order-aware update (no read-modify-write race)
update orders
   set status = ?, filled_quantity = ?, last_sequence = ?, updated_at = ?
 where id = ? and last_sequence < ?;          -- 0 rows updated = duplicate or stale -> ignore
```
- Add `@Version` to `OrderEntity` for any HTTP-driven edits (optimistic locking fits: low contention).
- Keep **one owner per piece of state**: the engine owns order lifecycle state, and the orders table is a *projection* of the engine's events. Amendments go *through the engine* (as a command on the same partition), not straight to the DB.

---

# Part 3 — Fix designs for the critical findings (PROPOSED, not implemented)

These are the strongest "my contribution" candidates. Implementing any of them needs JDK 21 + Docker to build and test.

## Fix A: Reliable, idempotent order placement (findings #2, #10; scenarios 2 and 3)

```mermaid
sequenceDiagram
    participant C as Client
    participant O as OrderService
    participant ODB as orderdb
    participant W as WalletService
    participant R as Outbox relay
    participant K as Kafka
    C->>O: POST /orders (idempotencyKey)
    O->>ODB: TX1: INSERT idempotency_keys(IN_PROGRESS, request_hash) + INSERT orders(PENDING) -- flushed immediately
    alt duplicate key
        ODB-->>O: unique violation
        O-->>C: stored response (COMPLETED) / 409 (IN_PROGRESS) / 422 (different body)
    end
    O->>W: reserve(orderId)  [no DB tx open; 2s timeout; idempotent per orderId]
    alt insufficient funds
        O->>ODB: TX2: orders=REJECTED, key=COMPLETED
        O-->>C: 409 INSUFFICIENT_FUNDS
    else reserved
        O->>ODB: TX2: orders=NEW + INSERT outbox(order-created) + key=COMPLETED
        O-->>C: 201 Created
        R->>ODB: poll unsent outbox rows (or Debezium CDC)
        R->>K: publish keyed by symbol, then mark sent
    end
    Note over O,W: crash between steps -> sweeper: PENDING older than 1 min -> ask wallet -> finish or release
```
Required changes:
1. `idempotency_keys` gains `status` and `request_hash`; it's inserted first with `saveAndFlush` (or `Persistable`), so the unique key acts as a lock.
2. `WalletService.reserve` becomes idempotent: an existing reservation with the same orderId and amount returns 200 instead of 400.
3. New `outbox(id, aggregate_id, topic, key, payload JSON, created_at, sent_at)` table and a relay. Consumers already tolerate duplicates (at-least-once), and the outbox makes "DB committed ⇔ event will be published" true.
4. Use the `REJECTED` status (it already exists in `OrderStatus` but is never used).

## Fix B: Settlement/release ordering (finding #3)

**Root cause:** trades and statuses go to **different topics**, read by **different consumer groups**, so their relative order is lost.
**Option 1 (recommended): one event per match.** The engine publishes a single `MatchResult` event (trades + statuses) to one topic, keyed by symbol. The wallet consumes it in **one** transaction: settle all trades first, then release the leftovers of terminal orders. Ordering is guaranteed by construction.
**Option 2: deferred release.** The terminal status event carries `tradeCount` for that order. The wallet records `settled_trades` per reservation and only releases when `settled_trades == tradeCount`. More moving parts.
**Also, either way:** `consumeReservation` must require `status == RESERVED`, and mark `CONSUMED` when the amount hits zero (that enum value exists but is never set).

## Fix C: Cancel overtaking create (finding #4)

Put both commands on **one topic** (`order-commands`, keyed by symbol), so cancel and create for a symbol share a partition and keep their order. Defence in depth: the engine keeps a small "pending cancels" set with a TTL for unknown order IDs, applied if the create arrives later.

## Fix D: Internal endpoints and IDOR (findings #1, #11)

1. Gateway: only route public paths. Move `reserve`/`release` under `/internal/**`, which the gateway doesn't route, and require service-to-service authentication (mTLS or a signed internal token).
2. Gateway adds `X-User-Id` from the JWT subject (and strips any client-supplied one). Services ignore `userId` from the body and query string.
3. Services aren't published on host ports in production (only the gateway is).

## Fix E: Small, safe first contributions (good warm-ups)

| Change | Files | Risk |
|---|---|---|
| Handle `WebClientResponseException` → 409/400 instead of 500 | order-service `GlobalExceptionHandler` | Very low |
| `NoSuchElementException` → 404 | 3 handlers | Very low |
| Uppercase the symbol **before** validating it | `OrderService.validate` | Very low |
| Precompile the symbol regex | `OrderService` | Very low |
| `@NotNull` on `BalanceRequest`/`ReserveRequest` fields | wallet DTOs | Very low |
| Reject cancel on FILLED/CANCELLED orders with 409 | `OrderService.cancel` | Low |
| WebClient timeout | `OrderService` | Low |
| Drop the redundant indexes (new Flyway `V2__…sql`; never edit V1) | migrations | Low |

---

# Part 4 — SQL practice on this schema (MySQL 8)

```sql
-- Q1. Users with more than 5 open orders  (GROUP BY + HAVING)
select user_id, count(*) as open_orders
from orders
where status in ('NEW', 'PARTIALLY_FILLED')
group by user_id
having count(*) > 5;

-- Q2. VWAP (volume-weighted average price) per symbol, last 24h
select symbol, sum(price * quantity) / sum(quantity) as vwap, sum(quantity) as volume
from trades
where executed_at >= now(6) - interval 1 day
group by symbol;

-- Q3. Top 5 users by traded notional (each trade counts for both sides)  (UNION ALL + aggregate)
select user_id, sum(notional) as total_notional
from (
    select buyer_user_id  as user_id, price * quantity as notional from trades
    union all
    select seller_user_id as user_id, price * quantity as notional from trades
) t
group by user_id
order by total_notional desc
limit 5;

-- Q4. Latest event per order  (window function)
select order_id, status, reason, created_at
from (
    select e.*, row_number() over (partition by order_id order by created_at desc) as rn
    from order_events e
) x
where rn = 1;

-- Q5. Orders together with how many status events they have  (LEFT JOIN keeps orders with 0 events)
select o.id, o.status, count(e.id) as event_count
from orders o
left join order_events e on e.order_id = o.id
group by o.id, o.status;

-- Q6. Second-highest trade price for BTC-USD  (classic)
select max(price) from trades
where symbol = 'BTC-USD'
  and price < (select max(price) from trades where symbol = 'BTC-USD');
-- or: select distinct price from trades where symbol='BTC-USD' order by price desc limit 1 offset 1;

-- Q7. Running available balance from the ledger  (window SUM)
select created_at, reason, available_delta,
       sum(available_delta) over (order by created_at, id) as running_available
from wallet_transactions
where user_id = ? and asset = 'USD'
order by created_at, id;

-- Q8. Data-quality check: orders whose filled quantity exceeds quantity (should return nothing)
select id, quantity, filled_quantity from orders where filled_quantity > quantity;

-- Q9. Anti-join: orders the engine never reported on (only the 'accepted' event exists)  (NOT EXISTS)
--     e.g. orders lost by finding #2 (Kafka send failed) or #5 (engine restarted)
select o.id, o.created_at from orders o
where o.created_at < now(6) - interval 5 minute
  and not exists (select 1 from order_events e
                  where e.order_id = o.id and not (e.reason <=> 'accepted'));   -- <=> is MySQL's NULL-safe equals

-- Q10. Orders with no trade at all  -- NOT possible in production SQL: orders and trades live in different DBs.
-- Answer in interview: API composition, or a CQRS/analytics store (warehouse) that ingests both via Kafka/CDC.
```
(Q9 detail: engine status events have `reason = NULL` for normal fills, so a plain `e.reason <> 'accepted'` would **skip** them, because comparing with NULL gives NULL, not true. `<=>` treats NULL as a value. The ANSI SQL spelling is `IS DISTINCT FROM`, which MySQL doesn't support.)

---

## Self-check
1. Why does `WalletService` use both `@Version` and `FOR UPDATE`? Which one actually prevents the lost update?
2. Describe the `applyTrade` deadlock with four lock acquisitions. Why do the two trades need to be on **different** symbols for it to happen?
3. Which reconciliation query detects finding #3 after it happens, and what would it show?
4. Explain to a non-engineer why "save the order, call the wallet, send to Kafka" can't be made atomic, and what an outbox changes.
