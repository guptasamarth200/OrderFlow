# OrderFlow Execution Flows

Every feature, traced from the API to the database and back, with its failure paths. Based on reading the code; nothing here has been run.

## 0. Key JPA behaviour

Entities assign `id = UUID.randomUUID()` in Java. Spring Data's `save()` therefore treats them as existing and calls `merge()`:
1. one **extra SELECT** per new entity
2. the **INSERT waits until flush/commit**

`Wallet`'s `@Version` is a primitive `long`, so it can't signal "new", and the same applies.

## 1. Register: `POST /auth/register`

`AuthController.register` → `AuthService.register` (one transaction):
- `findByEmail` → BCrypt-12 hash → save `UserAccount`
- `issue()`: JWT (sub = userId, role, 900 s) + random refresh token; only its SHA-256 is stored, with a 30-day expiry

Responses:
- **200** `AuthResponse{userId, accessToken, refreshToken, role}`
- **400** invalid input, or email already registered
- **500** same email in a different case (checked raw, saved lowercased → unique key), or two concurrent registrations

## 2. Login: `POST /auth/login`

`findByEmail(lowercased)` → `passwordEncoder.matches` → `issue()`, which writes a new refresh-token row on every login.
Both a wrong email and a wrong password give the same 400 "invalid credentials".

## 3. Wallet

| Endpoint | Service method | SQL | Errors |
|---|---|---|---|
| `POST /wallet/deposit` | `deposit` → `lockOrCreate` | `SELECT … FOR UPDATE`; if missing, `INSERT` (flushed); `UPDATE … version` + `INSERT wallet_transactions(DEPOSIT)` at commit | 400 if amount ≤ 0; 500 if amount or userId is missing (no `@NotNull`); 500 on concurrent first deposits (deadlock or duplicate key) |
| `POST /wallet/withdraw` | `withdraw` → `lockExisting` | the same pattern | 400 wallet not found / insufficient funds |
| `GET /wallet/{userId}` | `balances` | `SELECT … WHERE user_id=?` | — |
| `POST /wallet/reserve` (internal) | `reserve` | check `findByOrderId` → lock → available −, reserved + → audit `RESERVE` → insert reservation | 400 duplicate / not found / insufficient |
| `POST /wallet/release/{orderId}` (internal) | `release` | if `RESERVED`: lock → reserved −, available + → `RELEASED` → audit | 400 if no reservation. **Reachable through the gateway (#11).** |

## 4. Place order: `POST /orders`

`OrderController.place` → `OrderService.place` (one transaction):
1. `findByUserIdAndKey`. If found → `DuplicateOrderException` → **200 with the original order**.
2. `validate()`:
   - symbol must match `[A-Z0-9]{2,12}-[A-Z0-9]{2,12}`, checked **before** uppercasing, so lowercase is rejected
   - LIMIT needs a price
   - MARKET BUY needs a price, used as a guard
3. Build `OrderEntity` (NEW), then `orders.save`, `record(NEW,"accepted")`, `idempotencyKeys.save`. All INSERTs are deferred.
4. `reserveFunds`: **blocking HTTP** to the wallet. BUY reserves `qty × price` of the quote asset; SELL reserves `qty` of the base asset. The wallet commits on its own.
5. `kafkaTemplate.send(order-created, key=symbol)`: fire-and-forget.
6. Return `toResponse(order)`. **The commit happens here, and the INSERTs run now.**

So the effective order of side effects is: **wallet commit → Kafka send → order DB commit.**

| Failure | Outcome |
|---|---|
| Validation | 400 |
| Insufficient funds / no wallet | wallet 400 → `WebClientResponseException` → **500**; order rolled back |
| Wallet down / slow | 500, or a hang (no timeout); a DB connection is held meanwhile |
| Kafka send fails | Order NEW forever, funds reserved, the engine never sees it (#2) |
| Commit fails after send | The engine has an order the DB doesn't (#2) |
| Concurrent identical requests | Both reserve and both publish; one commit fails on the unique key → **a phantom order trades** (#10) |

## 5. Matching: `order-created` → engine

`OrderCommandConsumer.orderCreated` → `MatchingEngineService.accept` → `books.computeIfAbsent(symbol, OrderBook::new)` → `OrderBook.add` (`synchronized`):
- While the incoming order has quantity and the best opposite price crosses (a MARKET order always crosses):
  - take the oldest resting order at the best price
  - **stop if it's the same user** (self-trade → the incoming remainder is CANCELLED)
  - fill `min(qty)` and emit a trade **at the resting order's price**
  - remove filled orders and empty levels
- Remainder: LIMIT rests (FIFO tail + `orderIndex`); MARKET is CANCELLED.
- `publish()`: trades → `trade-executed`, statuses → `order-status-updated`, depth(10) → `market-data-updated`.

These are different topics, so **there's no ordering between them**.

### Worked example
S deposits 5 BTC and sells 1 @ 65,000 (reserve 1 BTC; it rests). B deposits 100,000 USD and buys 1 @ 65,100 (reserve 65,100 USD). The trade executes at **65,000**.
- Settlement: B's USD reserved 65,100 → 100; B's BTC +1; S's BTC reserved 1 → 0; S's USD +65,000.
- B's FILLED release: the leftover 100 → available. B ends with 35,000 USD + 1 BTC; S with 4 BTC + 65,000 USD.
- Totals are conserved (100,000 USD, 5 BTC).

## 6. After a match

| Consumer (group) | Topic | Action |
|---|---|---|
| `TradeSettlementConsumer` (wallet-service-settlement) | trade-executed | `applyTrade`: lock 4 wallets (buyer then seller), consume both reservations, 4 audit rows. DLQ after 5 retries. |
| `OrderStatusReservationConsumer` (wallet-service-reservations) | order-status-updated | On FILLED/CANCELLED/REJECTED → `release` the leftover |
| `OrderStatusConsumer` (order-service-status) | order-status-updated | `applyStatus`: overwrite status and filled quantity, append an `order_events` row (no dedupe or ordering guard) |
| `TradeConsumer` (trade-service) | trade-executed | `persist` if `!existsById` |
| `MarketDataConsumer` (2 groups) | depth, trades | in-memory ticker, depth, last 100 trades |
| `NotificationConsumer` (2 groups) | status, trades | log (probably fails to read the JSON, #8) |

**Race (#3):** if FILLED is released before the trade is settled, the full reservation goes back to available and is then consumed again. `reserved` would go negative; the CHECK rejects the settlement, which goes to the DLQ. The trade is recorded, but **no money moved**.

## 7. Cancel: `DELETE /orders/{id}?userId=`

`OrderService.cancel`: `findById().orElseThrow()` → owner check against the **client-supplied** userId → send `order-cancelled`. **No DB change**, and the response is 200 immediately.
Engine: `OrderBook.cancel` → `orderIndex` gives the price level → scan the queue for (orderId, userId) → remove it → CANCELLED + depth. Then order-service sets CANCELLED and the wallet releases the leftover.

| Case | Outcome |
|---|---|
| Unknown order | 400 (should be 404) |
| Another user's order | 400 |
| Already FILLED | 200, the engine does nothing, the user is never told |
| Cancel processed before create (different topics, #4) | Nothing happens, and the order rests forever |
| Partially filled | Remainder cancelled; the filled part stands |

## 8. Reads

| Endpoint | Query | Index |
|---|---|---|
| `GET /orders/open` | `user_id=? AND status IN (NEW, PARTIALLY_FILLED)` | `idx_orders_user_status` ✅ |
| `GET /orders/history` | `user_id=? ORDER BY created_at DESC` | filesort ⚠️; no pagination |
| `GET /trades/{symbol}` | top 100 by `executed_at DESC` | `idx_trades_symbol_time` ✅ |
| `GET /trades/user/{id}` | `buyer=? OR seller=?` + sort | index merge / scan ⚠️ |
| `GET /market-data/ticker|order-book|depth|trades/{symbol}` | in-memory maps | an unknown symbol gives 200 with an empty body |

## 9. One-line responsibility per class

`JwtTokenService` creates and checks JWTs · `TopicNames` holds topic constants · `OrderCommand`/`CancelOrderCommand` are commands to the engine · `OrderStatusEvent`/`TradeExecutedEvent`/`MarketDepthEvent` are events from it · `GatewaySecurityConfig` does JWT and authentication rules · `RateLimitConfig` chooses the rate-limit key · `AuthService` handles register, login and tokens · `WalletService` is the money ledger under row locks · `WalletRepository.lockByUserIdAndAsset` is the `FOR UPDATE` query · `KafkaErrorConfig` does retry + DLQ · `OrderService` handles order intake and applying status · `OrderBook` does price-time matching for one symbol · `BookOrder` is an in-book order whose quantity only shrinks · `MatchResult` holds one match's output · `MatchingEngineService` holds the books and publishes results · `TradeService` stores trades idempotently and serves history · `MarketDataService` is the in-memory read model · `NotificationService` is a stub.
