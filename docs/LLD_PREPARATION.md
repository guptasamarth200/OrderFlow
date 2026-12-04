# LLD Interview Preparation, Grounded in OrderFlow

Seven problems. The first five connect directly to OrderFlow code, so you can say "in the project I studied, this is done like X; here's how I'd design it properly". The last two (cart, coupons) are **NOT IMPLEMENTED** in OrderFlow and are generic e-commerce practice.

Every problem has a runnable, self-checking Java implementation (Java 17+):

| # | Problem | Code | OrderFlow link |
|---|---|---|---|
| 1 | Order Management / Matching | [OrderMatchingLld.java](lld/OrderMatchingLld.java) | `OrderBook`, `OrderService` (IMPLEMENTED) |
| 2 | Order Status Tracking | [OrderStatusLld.java](lld/OrderStatusLld.java) | `OrderService.applyStatus` (PARTIALLY: no transition rules) |
| 3 | Inventory Management | [InventoryLld.java](lld/InventoryLld.java) | `WalletService` reserve/release (analogous, IMPLEMENTED) |
| 4 | Payment Processing | [PaymentLld.java](lld/PaymentLld.java) | NOT IMPLEMENTED (deposit is fake). Settlement is the nearest analogue. |
| 5 | Notification System | [NotificationLld.java](lld/NotificationLld.java) | `NotificationService` (stub that only logs) |
| 6 | Shopping Cart | [ShoppingCartLld.java](lld/ShoppingCartLld.java) | NOT IMPLEMENTED |
| 7 | Coupon & Discount Engine | [CouponEngineLld.java](lld/CouponEngineLld.java) | NOT IMPLEMENTED |

Run all of them: `Get-ChildItem docs\lld\*.java | % { java $_.FullName }` (PowerShell) or `for f in docs/lld/*.java; do java "$f"; done` (bash).
All seven were run on Java 17 and printed `all checks passed`.

---

## The 45-minute LLD interview script

| Minutes | Do | Avoid |
|---|---|---|
| 0–5 | **Clarify requirements.** Ask 4–6 questions and write down FRs and NFRs. Agree on scope: "I'll skip auth and persistence; repositories will be interfaces." | Starting to code immediately |
| 5–12 | **Entities and relationships.** Nouns become classes, verbs become methods. Draw a class diagram. | Designing 20 classes |
| 12–17 | **Interfaces at the points of change.** "What's likely to vary?" Order types, channels, discount rules. Those become interfaces. | An interface on everything |
| 17–35 | **Code the core flow.** One happy path end to end, plus the most important invariant. | Getters, setters, boilerplate |
| 35–42 | **Edge cases and concurrency.** Duplicates, races, failures halfway through. | Ignoring threads entirely |
| 42–45 | **Extensibility.** "To add X, I'd add a new class implementing Y. Nothing else changes." | Claiming the design is perfect |

**Universal edge-case checklist:** null or zero or negative input · duplicate request (idempotency) · two threads at once · failure halfway (what's half-written?) · the same event twice or out of order · limits and overflow · money as `BigDecimal` (never `double`) · time zones and clocks.

---

## 1. Order Management System (with matching)

### Requirements gathering (questions to ask)
1. Which order types? (LIMIT and MARKET; IOC as an extension)
2. How are buyers and sellers matched? (**Price-time priority:** best price first, then oldest first)
3. At what price does a trade execute? (The **resting** order's price, called the maker price)
4. Partial fills allowed? (Yes)
5. Cancel? (Only resting orders, only by their owner)
6. Multiple symbols? (Yes; books are independent)
7. Self-trading? (Prevent it)

### Functional requirements
Place an order, match it, rest the remainder (LIMIT) or cancel it (MARKET/IOC), cancel a resting order, publish trades.

### Non-functional requirements
- Low latency: no database in the matching path. OrderFlow does this: IMPLEMENTED.
- Deterministic: the same input sequence gives the same trades, so state can be rebuilt by replay.
- Thread-safe per symbol.
- Money exact: `BigDecimal`.

### Entities and relationships
- `Order` (id, user, symbol, side, type, price, qty, remaining, status)
- `Trade` (buyOrderId, sellOrderId, price, qty)
- `OrderBook` 1 — * price levels; each level 1 — * `Order` in FIFO order
- `MatchingEngine` 1 — * `OrderBook` (one per symbol)

### Class diagram
```mermaid
classDiagram
    class MatchingEngine {
      -Map~String,OrderBook~ books
      -Map~OrderType,MatchPolicy~ policies
      -List~OrderRule~ rules
      -List~TradeListener~ listeners
      +submit(Order) List~Trade~
      +cancel(symbol, orderId) boolean
    }
    class OrderBook {
      -TreeMap bids  "price desc -> LinkedHashMap"
      -TreeMap asks  "price asc  -> LinkedHashMap"
      -Map~String,Order~ index
      +add(Order, MatchPolicy) List~Trade~
      +cancel(orderId) boolean
    }
    class Order {
      -BigDecimal remaining
      -Status status
      +fill(qty)
      +cancel()
    }
    class MatchPolicy {
      <<interface>>
      +crosses(Order, BigDecimal) boolean
      +restsRemainder() boolean
    }
    class OrderRule { <<interface>> +check(Order) }
    class TradeListener { <<interface>> +onTrade(Trade) }
    MatchPolicy <|.. LimitPolicy
    MatchPolicy <|.. MarketPolicy
    MatchPolicy <|.. IocPolicy
    MatchingEngine o-- OrderBook
    MatchingEngine --> MatchPolicy
    MatchingEngine --> OrderRule
    MatchingEngine --> TradeListener
    OrderBook o-- Order
```

### Important methods
`OrderBook.add(order, policy)`: while the order has quantity and the best opposite price crosses, fill against the oldest order at that price; then rest the remainder or cancel it.
`OrderBook.cancel(id)`: index lookup, O(1) removal from the level, drop the level if empty.

### Patterns and SOLID
- **Strategy** (`MatchPolicy`) → **Open/Closed**: IOC was added without touching `OrderBook`.
- **Chain of Responsibility** (`OrderRule`s) → **Single Responsibility**: one rule per class.
- **Observer** (`TradeListener`) → the engine doesn't know who consumes trades.
- **Facade** (`MatchingEngine`) hides books, policies and rules behind `submit`/`cancel`.

### OrderFlow comparison
| Aspect | OrderFlow `OrderBook` | This design |
|---|---|---|
| Order types | `if (type == MARKET)` branches | `MatchPolicy` strategy |
| MARKET BUY price guard | Not enforced (finding #6) | Enforced by `MarketPolicy` |
| Price level | `ArrayDeque`; cancel scans it, O(k) | `LinkedHashMap`; cancel O(1), still FIFO |
| Validation | `OrderService.validate` if/else | Rule chain |
| Self-trade prevention | IMPLEMENTED (cancels the incoming remainder) | Not shown; would be another strategy |

### Edge cases
A MARKET order hits an empty book (cancel it, don't rest it) · a partial fill across several levels · cancel an unknown or already-filled order (return false) · a second cancel (no-op) · price `null` on a LIMIT order (rejected by a rule) · quantity ≤ 0 · the same user on both sides.

### Extensibility
FOK (fill-or-kill): a policy that pre-checks available volume. STOP orders: a trigger book watching last price. Fees: a `FeeCalculator` strategy. Multiple engines: shard symbols by Kafka partition (Phase 7).

---

## 2. Order Status Tracking

### Requirements gathering
What states exist? Which transitions are legal? Can events arrive twice or out of order (yes, with Kafka at-least-once delivery)? Who needs to be told about a change? Must the history be kept?

### FR / NFR
- FR: apply fill, cancel and reject events; keep the history; notify listeners; query the current status.
- NFR: **idempotent** (a redelivered event has no effect), **order-safe** (an older event can't overwrite a newer one), never an illegal transition, auditable.

### State diagram
See [DESIGN_PATTERNS.md §12](DESIGN_PATTERNS.md#12-state).

### Class diagram
```mermaid
classDiagram
    class TrackedOrder {
      -BigDecimal quantity
      -BigDecimal filled
      -OrderState state
      -long lastSequence
      -Set~String~ appliedEventIds
      -List~StatusChange~ history
      +apply(StatusEvent) ApplyResult
    }
    class OrderState {
      <<interface>>
      +status() Status
      +onFill(order, qty) OrderState
      +onCancel(order) OrderState
      +onReject(order) OrderState
    }
    class ActiveState { <<abstract>> }
    OrderState <|.. ActiveState
    ActiveState <|-- NEW
    ActiveState <|-- PARTIALLY_FILLED
    OrderState <|.. FILLED
    OrderState <|.. CANCELLED
    OrderState <|.. REJECTED
    TrackedOrder --> OrderState
    TrackedOrder --> StatusListener
```

### Important method
`apply(event)`:
1. If the `eventId` was seen before → `DUPLICATE`.
2. If `sequence ≤ lastSequence` → `STALE`.
3. Otherwise delegate to `state.onX(...)`. An illegal transition throws, and `apply` turns that into `INVALID_TRANSITION`.
4. Record the history and notify listeners.

### Patterns and SOLID
**State** (each state owns its legal transitions) · **Observer** (`StatusListener`) · **Open/Closed** (a new state such as `PENDING_CANCEL` is a new class) · **Liskov** (every `OrderState` can stand in for any other; the terminal states keep the contract by throwing).

### OrderFlow comparison: PARTIALLY IMPLEMENTED
`OrderService.applyStatus` sets the status and filled quantity directly, without dedupe, sequence or transition checks. `OrderStatusEvent` has an `eventId`, but nothing uses it for dedupe, and it has **no per-order sequence number**. PROPOSED: the engine adds `sequence` (it is the single writer per symbol, so it can count reliably), and order-service stores `last_sequence` on the `orders` row.

### Edge cases
Overfill (rejected) · cancel after FILLED (invalid) · reject after a partial fill (invalid: only NEW can be rejected) · duplicate fill (ignored, not double-counted) · an old CANCEL arriving after a newer FILL (stale).

### Extensibility
`EXPIRED` (good-till-time orders), `PENDING_CANCEL` (cancel requested but not yet confirmed: OrderFlow's real gap between the HTTP 200 and the engine acting), persistence through a `history` table (OrderFlow already has `order_events`).

---

## 3. Inventory Management

> **OrderFlow mapping (memorize this; it's how you connect e-commerce questions to your project).**
> Inventory **is** OrderFlow's wallet. `available` = sellable stock, `reserved` = held for pending orders, `BalanceReservation` = per-order hold, `release` = cancel, `consume` = ship.

### Requirements gathering
Reserve at add-to-cart or at checkout? (Checkout.) What if payment fails? (Release.) Multi-item orders all-or-nothing? (Yes.) Do reservations expire? (Yes, with a TTL, as an extension.) One warehouse or many?

### FR / NFR
- FR: add stock, reserve (multi-SKU, all-or-nothing), commit, release, query availability.
- NFR: **never oversell** (two users, one item), idempotent reserve per order, **no deadlocks**, available + reserved never negative.

### Class diagram
```mermaid
classDiagram
    class InventoryService {
      -Map~String,StockItem~ stock
      -Map~String,Reservation~ reservations
      -Map~String,ReentrantLock~ locks
      +addStock(sku, qty)
      +reserve(orderId, lines) boolean
      +commit(orderId)
      +release(orderId)
    }
    class StockItem { sku; int available; int reserved }
    class Reservation { orderId; Map lines; ReservationStatus status }
    InventoryService o-- StockItem
    InventoryService o-- Reservation
```

### Important method: `reserve(orderId, lines)`
1. Lock every SKU **in sorted order**.
2. Return the existing result if this `orderId` already has a reservation.
3. Phase 1: check all lines. Phase 2: apply all lines.
4. Record the reservation and unlock in reverse order.

### Concurrency design (the core of this question)
| Approach | How | OrderFlow |
|---|---|---|
| In-memory lock per SKU | `ReentrantLock` per SKU (this design) | — |
| DB pessimistic lock | `SELECT … FOR UPDATE` | **IMPLEMENTED** in `WalletRepository.lockByUserIdAndAsset` |
| DB optimistic lock | `@Version`, retry on conflict | **IMPLEMENTED** too (`Wallet.version`, redundant alongside the row lock) |
| Atomic conditional update | `UPDATE stock SET available = available - ? WHERE sku = ? AND available >= ?` and check the affected row count | PROPOSED: no read needed, works across instances |
| DB constraint as a safety net | `CHECK (available >= 0)` | **IMPLEMENTED** (`chk_wallet_non_negative`) |

**Deadlock prevention.** Always acquire locks in one global order (sorted SKU). OrderFlow's `WalletService.applyTrade` locks buyer rows, then seller rows. Two opposite trades can lock the same rows in opposite order, and MySQL then kills one transaction with a deadlock error. PROPOSED fix: sort the four `(userId, asset)` keys before locking.

Tested in [InventoryLld.java](lld/InventoryLld.java): 50 threads race for 1 unit and exactly 1 wins; {A,B} and {B,A} reservations from two threads complete without deadlock.

### Edge cases
Reserve the same order twice (idempotent) · release twice (no-op) · commit after release (illegal) · one SKU of three is missing (nothing reserved) · quantity ≤ 0.

### Extensibility
Reservation TTL (a scheduled sweep releases expired holds; OrderFlow has the same need for orders orphaned when the engine restarts) · multiple warehouses (a `FulfilmentStrategy` picks the warehouse) · backorders.

---

## 4. Payment Processing

> **OrderFlow: NOT IMPLEMENTED.** `POST /wallet/deposit` credits any amount with no payment. Say this plainly. The nearest real concept is trade settlement (`WalletService.applyTrade`): it moves value between two parties atomically, under locks, with an audit trail.

### Requirements gathering
Payment methods (card, UPI)? One-step capture, or authorize then capture? Refunds (full or partial)? Which provider(s)? What happens on a timeout, when you don't know if the charge happened?

### FR / NFR
- FR: pay for an order, refund, query status, support multiple providers.
- NFR: **never charge twice** (idempotency key), safe retries on timeouts, exact money (`BigDecimal`, scale 2 for fiat), full audit, provider-independent business code.

### Class diagram
```mermaid
classDiagram
    class PaymentService {
      -Map~String,PaymentGateway~ gatewaysByMethod
      -Map~String,Payment~ byIdempotencyKey
      +pay(key, orderId, Money, method, token) Payment
      +refund(key) Payment
    }
    class PaymentGateway {
      <<interface>>
      +charge(key, Money, token) GatewayResult
      +refund(ref, Money) GatewayResult
    }
    class CardGatewayAdapter
    class FakeCardSdk { +createCharge(cents, currency, source, idemKey) Map }
    class Payment { status; attempts; gatewayReference; +captured() +failed() +refunded() }
    PaymentGateway <|.. CardGatewayAdapter
    CardGatewayAdapter --> FakeCardSdk : adapts
    PaymentService --> PaymentGateway
    PaymentService o-- Payment
```

### Important method: `pay(...)`
1. `computeIfAbsent(idempotencyKey)` gives one `Payment` per key, atomically.
2. Lock that payment.
3. If the key was reused with a **different** amount or order, reject it.
4. If the payment already finished, return the original result.
5. Charge, retrying only **retryable** failures with the **same** key (the provider dedupes).
6. Move to CAPTURED or FAILED.

### Patterns and SOLID
**Adapter** (SDK shape → our interface) · **Strategy** (gateway chosen by payment method) · **State** (CREATED → CAPTURED/FAILED → REFUNDED; double refund is impossible) · **DIP** (`PaymentService` depends on the `PaymentGateway` interface).

### The key insight: idempotency
| | OrderFlow `idempotency_keys` | This design |
|---|---|---|
| Key scope | (userId, key) unique | key |
| Replay returns the original | ✅ | ✅ |
| Rejects key reuse with a different payload | ❌ | ✅ |
| Safe under concurrent duplicates | ❌ finding #10 | ✅ (`computeIfAbsent` + per-payment lock) |

### Edge cases
A timeout after the provider actually charged (retry with the same key, and the provider returns the same charge) · decline (don't retry) · sub-cent amount (rejected) · refund before capture (illegal) · double refund (illegal) · **payment succeeded but order creation failed** → refund or retry order creation through a saga. Phase 6 covers this scenario.

### Extensibility
Authorize/capture split (add AUTHORIZED) · partial refunds (a list of refunds whose total is at most the captured amount) · webhooks from the provider (verify the signature, dedupe by event id) · reconciliation job (compare our records with the provider's settlement report daily).

---

## 5. Notification System

> **OrderFlow:** `notification-service` consumes `order-status-updated` and `trade-executed`, but only **logs** them. PARTIALLY IMPLEMENTED. Kafka already gives system-level Observer. This is the design inside the service.

### Requirements gathering
Channels (email, SMS, push)? Per-user preferences? Templates and localization? Delivery guarantees (at least once, no duplicates the user can see)? Rate limits (don't SMS a user 100 times for 100 partial fills)? Priority (security alerts vs. marketing)?

### FR / NFR
- FR: react to domain events, render a message, send it on the user's preferred channels, retry, record failures.
- NFR: a duplicate event must not produce a duplicate message · one channel's outage must not block the others · retries with backoff · easy to add a channel.

### Class diagram
```mermaid
classDiagram
    class EventBus { +subscribe(Class, Consumer) +publish(Object) }
    class NotificationService {
      -Map~Channel,NotificationSender~ senders
      -Map~String,Set~Channel~~ preferences
      -Set~String~ processedEventIds
      +deadLetters
    }
    class NotificationSender { <<interface>> +channel() +send(Notification) }
    class RetryingSender { -NotificationSender delegate }
    NotificationSender <|.. EmailSender
    NotificationSender <|.. SmsSender
    NotificationSender <|.. PushSender
    NotificationSender <|.. RetryingSender
    RetryingSender o-- NotificationSender : decorates
    EventBus --> NotificationService : notifies
    NotificationService --> NotificationSender
```

### Patterns and SOLID
**Observer** (EventBus; across services it's Kafka) · **Strategy** (a sender per channel) · **Decorator** (`RetryingSender` adds retries to any sender; a rate-limit or metrics decorator would stack the same way) · **OCP** (WhatsApp = one new class) · **SRP** (the sender only sends; the service decides who and what).

### Edge cases
Duplicate Kafka delivery (dedupe by `eventId`; OrderFlow's `OrderStatusEvent.eventId` is a random UUID per event, so that works) · user without preferences (default channel) · provider down (retry, then dead letter) · bursts of partial fills (batch or debounce per order: PROPOSED).

### Extensibility
Templates per locale · quiet hours · digest emails (aggregate over a time window) · a priority queue so OTPs beat marketing.

---

## 6. Shopping Cart (generic practice; NOT IMPLEMENTED in OrderFlow)

### Requirements gathering
Guest carts? Max quantity per item? Does the price lock at add time? (No: re-price at checkout and warn.) Is stock reserved at add time? (No: at checkout.) Does the cart persist across devices?

### FR / NFR
- FR: add, update quantity (0 = remove), view subtotal, checkout into an order draft.
- NFR: correct totals (`BigDecimal`), the cart is mutable but the checkout result is an immutable snapshot, catalog and stock are behind interfaces.

### Class diagram
```mermaid
classDiagram
    class Cart { -Map~String,CartItem~ items +add() +updateQuantity() +items() }
    class CartItem { Product product; int quantity; BigDecimal priceWhenAdded }
    class CheckoutService { +checkout(Cart) OrderDraft }
    class PriceCatalog { <<interface>> +currentPrice(sku) }
    class StockChecker { <<interface>> +available(sku) }
    class OrderDraft { <<record>> lines; total; warnings }
    Cart o-- CartItem
    CheckoutService --> PriceCatalog
    CheckoutService --> StockChecker
    CheckoutService ..> OrderDraft
```

### Decisions to say out loud
- `LinkedHashMap` keyed by SKU: the same product merges into one line, and display order is preserved.
- Re-price at checkout, because the price shown when adding can be stale. Surface changes as warnings.
- Checkout calls inventory **reserve** then **payment**. Problems 3 and 4 plug in here, which is the same reserve-then-act idea as OrderFlow's `OrderService.place`.

### Edge cases
Quantity 0 or negative · above the per-item max · price changed · out of stock at checkout · empty cart checkout · the same SKU added twice.

---

## 7. Coupon and Discount Engine (generic practice; NOT IMPLEMENTED in OrderFlow)

### Requirements gathering
Discount types (percentage with cap, flat, buy-X-get-Y)? Can coupons stack? (No: pick the best one.) Eligibility (min cart value, category, first order, date range)? Usage limits (per user, global)? Who applies them: the user by code, or automatic "best coupon"?

### FR / NFR
- FR: register coupons, find the best applicable one, redeem it (enforcing limits).
- NFR: the payable amount is never negative · limits hold under concurrency (check and consume atomically) · new rules and discount types need no engine changes.

### Class diagram
```mermaid
classDiagram
    class CouponEngine { +register(Coupon) +best(CartContext) Optional~Applied~ +redeem(code, CartContext) Applied }
    class Coupon { code; EligibilityRule rule; DiscountStrategy strategy; perUserLimit; globalRemaining }
    class EligibilityRule { <<interface>> +isSatisfiedBy(CartContext) +and(EligibilityRule) }
    class DiscountStrategy { <<interface>> +discount(CartContext) BigDecimal }
    DiscountStrategy <|.. PercentageOff
    DiscountStrategy <|.. FlatOff
    DiscountStrategy <|.. BuyXGetYFree
    CouponEngine o-- Coupon
    Coupon --> EligibilityRule
    Coupon --> DiscountStrategy
```

### Patterns
**Specification** (small rules combined with `and`) · **Strategy** (discount math) · **Builder** (`Coupon.builder(code, strategy).when(rule).perUserLimit(1).globalLimit(100).build()`).

### Edge cases
A discount bigger than the subtotal (cap at the subtotal) · percentage rounding (`HALF_UP`, scale 2) · a coupon expiring during checkout (evaluate with one `today` value) · two checkouts racing for the last global use (`synchronized` redeem; in a DB, `UPDATE … SET remaining = remaining - 1 WHERE remaining > 0`).

### Extensibility
Stacking rules (a `CombinationPolicy`) · user-segment rules · A/B testing · a coupon that depends on payment method.

---

## LLD self-test (answer aloud before the mock round)

1. In OrderFlow, why does `OrderBook` use `TreeMap` with `Comparator.reverseOrder()` for bids?
2. Your inventory `reserve` locks SKUs in sorted order. What exact failure does that prevent, and where in OrderFlow could that failure happen today?
3. A payment call times out. Is it safe to retry? What makes it safe?
4. Name three ways to make an order status update idempotent, and say which one OrderFlow already has the data for.
5. An interviewer says, "Add a WhatsApp channel." Which classes change in your notification design?
