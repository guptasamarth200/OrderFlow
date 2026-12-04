# Design Patterns in OrderFlow

Labels: **IMPLEMENTED** (in the repository) · **PARTIALLY IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED** (an improvement, not in the repository).

"Framework-provided" means Spring or a library applies the pattern for you. In an interview, say exactly that. Don't claim you wrote it.

Runnable examples for most PROPOSED designs are in [`docs/lld/`](lld/). Each runs with `java docs/lld/<File>.java` on Java 17+.

---

## Summary table

| Pattern | In OrderFlow? | Where |
|---|---|---|
| Singleton | IMPLEMENTED (framework-provided) | Every Spring bean: `OrderService`, `WalletService`, `MatchingEngineService` … |
| Factory Method | IMPLEMENTED | `@Bean` methods; `books.computeIfAbsent(symbol, OrderBook::new)` |
| Abstract Factory | NOT IMPLEMENTED | Rarely justified here |
| Builder | IMPLEMENTED (library-provided, used not written) | `Jwts.builder()`, `TopicBuilder`, `WebClient.Builder` |
| Strategy | PARTIALLY IMPLEMENTED | Framework: `PasswordEncoder`, `KeyResolver`. Domain: order types use `if/else` |
| Observer | IMPLEMENTED (distributed) | Kafka topics + `@KafkaListener` consumers |
| Adapter | NOT IMPLEMENTED (closest: `JwtTokenService` wrapper) | — |
| Decorator | NOT IMPLEMENTED in app code (Spring proxies are similar) | — |
| Repository | IMPLEMENTED | 9 Spring Data repositories |
| Dependency Injection | IMPLEMENTED | Constructor injection everywhere |
| Chain of Responsibility | IMPLEMENTED (framework) | Gateway `WebFilter` chain, Spring Security filter chain |
| State | NOT IMPLEMENTED | `OrderStatus` enum, transitions not enforced |
| Template Method | NOT IMPLEMENTED (`KafkaTemplate` is *not* this pattern) | — |

Patterns at the architecture level found in the code: **API Gateway**, **Database per Service**, **Publish–Subscribe**, **Idempotent Consumer** (`TradeService.persist`), **Dead Letter Channel** (wallet only), **Saga by choreography** (partial), **Multiton** (one `OrderBook` per symbol), **DTO**. The README mentions a **Transactional Outbox**, but it is NOT IMPLEMENTED.

---

## 1. Singleton

**Concept.** Exactly one instance of a class exists, and everyone shares it.
**Analogy.** A building has one fire-alarm control panel. Every floor reports to the same one.

**Problem it solves.** Shared state or expensive resources: a connection pool, a configuration object, a cache.

**In OrderFlow: IMPLEMENTED (framework-provided).** Spring beans are singleton-scoped by default. There is exactly one `MatchingEngineService` per JVM, which matters: its `ConcurrentHashMap<String, OrderBook> books` is the single in-memory source of truth for all order books. If Spring created two instances, half the orders would land in a different set of books.

**Not a Singleton:** `OrderBook`. There is one per **symbol**, created by `computeIfAbsent`. That is the **Multiton** pattern: one instance per key.

**Hand-written GoF Singleton:** NOT IMPLEMENTED, and it shouldn't be. `TopicNames` has a private constructor, but it's a constants holder, not a singleton.

**If you had to write one (interview question):**
```java
public enum IdGenerator {          // enum singleton: thread-safe, safe from serialization and reflection
    INSTANCE;
    private final AtomicLong next = new AtomicLong();
    public long nextId() { return next.incrementAndGet(); }
}
```

**Trade-offs.** Global state hides dependencies and makes unit tests depend on each other. A container-managed singleton injected through the constructor (what OrderFlow does) avoids both problems.
**Important:** a singleton is shared by many threads, so every field must be thread-safe. That's why `MatchingEngineService` uses `ConcurrentHashMap` and `OrderBook` methods are `synchronized`.

---

## 2. Factory Method

**Concept.** Put the "how to create this object" logic in one method, so callers don't use `new` with all the details.
**Analogy.** You order a "large pizza". The kitchen decides the dough, oven and timing.

**In OrderFlow: IMPLEMENTED.**
- `@Bean` methods are factory methods. `SecurityConfig.passwordEncoder()` returns `new BCryptPasswordEncoder(12)`, and `jwtTokenService(@Value secret)` returns `new JwtTokenService(secret, 900)`. Callers depend on the result and never on how it was built.
- `MatchingEngineService.accept`: `books.computeIfAbsent(command.symbol(), OrderBook::new)`. The constructor reference `OrderBook::new` acts as a factory, and the map makes it create-once-per-key.

**Missing, PROPOSED.** `MatchingEngineService.accept` builds a `BookOrder` inline with an 8-argument constructor taken from `OrderCommand`. A small factory makes the mapping reusable and testable:
```java
final class BookOrderFactory {
    static BookOrder from(OrderCommand c) {
        return new BookOrder(c.orderId(), c.userId(), c.symbol(), c.side(), c.type(), c.price(), c.quantity(), c.createdAt());
    }
}
```
**When to choose a factory over a constructor:** when the creation logic varies (choose a `MatchPolicy` by `OrderType`), when you want a meaningful name (`Order.limit(...)` in [OrderMatchingLld](lld/OrderMatchingLld.java)), or when you want to return a cached instance.
**When not to:** for a simple DTO. A record constructor is already clear.

---

## 3. Abstract Factory

**Concept.** A factory that creates a **family** of related objects that must be used together.
**Analogy.** An IKEA "living room set". Sofa, table and lamp come in the same style; you don't mix Scandinavian and Baroque.

**In OrderFlow: NOT IMPLEMENTED, and not needed today.** There's only one kind of market (spot), so there is no family of objects to vary.

**When it would become relevant (PROPOSED, only if the product grows):** OrderFlow adds a *futures* market alongside *spot*. Each market needs its own matching rules, fee calculator and settlement logic, and these must not be mixed:
```java
interface MarketComponentsFactory {
    MatchPolicy matchPolicy(OrderType type);
    FeeCalculator feeCalculator();
    SettlementService settlementService();
}
class SpotMarketFactory implements MarketComponentsFactory { ... }
class FuturesMarketFactory implements MarketComponentsFactory { ... }   // margin, funding rates, mark price
```
**Trade-off.** A lot of structure for a variation that may never happen. Mention it as "how I'd extend", never as "what I built".

---

## 4. Builder

**Concept.** Build a complex object step by step, especially one with many optional parameters, and finish with `build()`.
**Analogy.** A Subway sandwich. You choose bread, then fillings, then sauce, and only the ones you want.

**In OrderFlow: IMPLEMENTED (library-provided; used, not written).**
| Builder | Where |
|---|---|
| `Jwts.builder().subject(..).claims(..).issuedAt(..).expiration(..).signWith(key).compact()` | `JwtTokenService.createAccessToken` |
| `TopicBuilder.name(..).partitions(12).replicas(1).build()` | `KafkaTopicConfig` (order and wallet) |
| `WebClient.Builder` → `.baseUrl(walletUrl).build()` | `OrderService` constructor |

**Where a hand-written builder would help, PROPOSED.** `OrderEntity` is filled in by six setter calls in `OrderService.place`. Nothing stops code from forgetting `setSide()`, and the error only appears at DB insert. Options:
- **Records with constructors** are already used for DTOs and events. A constructor makes "forgot a field" a compile error.
- **A builder** pays off when there are many *optional* fields. The [`Coupon.builder(code, strategy).when(rule).perUserLimit(1).build()`](lld/CouponEngineLld.java) example takes the required fields in `builder(...)` and the optional ones as chained calls.

**When not to.** Small objects with only required fields. A constructor or record is simpler, and Lombok `@Builder` everywhere is a code smell.

---

## 5. Strategy

**Concept.** Several interchangeable algorithms behind one interface, chosen at runtime.
**Analogy.** Google Maps routing: by car, on foot or by bus. Same "get me there" request, different algorithm.

**In OrderFlow: PARTIALLY IMPLEMENTED.**
- Framework level, IMPLEMENTED: `AuthService` depends on `PasswordEncoder`. Swapping BCrypt for Argon2 changes one `@Bean` line. `RateLimitConfig` provides a `KeyResolver` strategy (rate-limit by user, else by IP).
- Domain level, NOT IMPLEMENTED: order-type behaviour is hard-coded in `OrderBook`:
  ```java
  private boolean crosses(BookOrder incoming, BigDecimal bestOppositePrice) {
      if (incoming.type() == OrderType.MARKET) return true;     // branch per type
      ...
  }
  // and in add():  if (... type() == OrderType.LIMIT) rest   /   if (... == MARKET) cancel
  ```
  Adding IOC (immediate-or-cancel) or FOK (fill-or-kill) means editing `OrderBook`, which violates the Open/Closed principle.

**PROPOSED (implemented and tested in [OrderMatchingLld.java](lld/OrderMatchingLld.java)):**
```java
interface MatchPolicy { boolean crosses(Order in, BigDecimal bestOpposite); boolean restsRemainder(); }
class LimitPolicy  implements MatchPolicy { ... rests = true  }
class MarketPolicy implements MatchPolicy { ... honours protection price, rests = false }  // fixes finding #6
class IocPolicy    implements MatchPolicy { ... rests = false }
Map<OrderType, MatchPolicy> policies = new EnumMap<>(OrderType.class);
```
Other natural Strategy candidates here: **self-trade prevention policy** (the README lists cancel-newest, cancel-oldest, decrement-and-cancel), and **fee calculation** (maker/taker fees).

**Trade-off.** More classes. For 2 stable cases, an `if` is fine. Introduce the pattern when a third case appears or the branches spread across several methods.

---

## 6. Observer (and Publish–Subscribe)

**Concept.** A subject notifies everyone who subscribed when something happens, without knowing who they are.
**Analogy.** A YouTube channel uploads one video, and every subscriber gets notified. The creator doesn't call each one.

**In OrderFlow: IMPLEMENTED, at system level through Kafka.** The matching engine publishes `TradeExecutedEvent` once. Four consumer groups react independently:

```mermaid
flowchart LR
    ME[MatchingEngineService.publish] -->|trade-executed| K[(Kafka)]
    K --> W[wallet: TradeSettlementConsumer]
    K --> T[trade: TradeConsumer]
    K --> MD[market-data: MarketDataConsumer.trade]
    K --> N[notification: NotificationConsumer.trade]
```
Adding a fifth consumer (e.g. a fraud detector) needs **zero changes** to the matching engine. That's the main benefit.

**How Kafka pub-sub differs from GoF Observer:**
| GoF Observer | Kafka pub-sub (OrderFlow) |
|---|---|
| Same process, synchronous call | Across processes, asynchronous |
| Subject holds a list of observers | The broker holds subscriptions; the publisher doesn't know who listens |
| Observer down = exception or skip | Consumer down = messages wait in the topic and are processed later |
| No ordering or durability | Ordered per partition, persisted, replayable |

**In-process Observer: NOT IMPLEMENTED.** An `EventBus` example is in [NotificationLld.java](lld/NotificationLld.java).

**Trade-offs.** Event flow is harder to follow ("who reacts to this?"). Ordering is only guaranteed per partition, which is the root of Phase 1 findings #3 and #4. Debugging needs tracing (Zipkin is wired).

---

## 7. Adapter

**Concept.** Wrap a class whose interface doesn't match what your code expects, and translate between the two.
**Analogy.** A travel plug adapter. The laptop and the wall socket both stay as they are.

**In OrderFlow: NOT IMPLEMENTED as a deliberate pattern.** Closest cases:
- `JwtTokenService` wraps the jjwt library behind two methods (`createAccessToken`, `parse`). Strictly, that's a **Facade** (a simplified interface), not an Adapter, because no existing interface is being matched.
- `OrderService.reserveFunds` calls `WebClient` directly. The HTTP details are mixed into business logic.

**PROPOSED for OrderFlow:**
```java
public interface WalletClient {                                    // what OrderService wants
    void reserve(UUID userId, UUID orderId, String asset, BigDecimal amount);
}
@Component
class HttpWalletClient implements WalletClient {                    // adapts WebClient + HTTP errors
    public void reserve(...) {
        try {
            webClient.post().uri("/wallet/reserve").bodyValue(...).retrieve().toBodilessEntity()
                     .timeout(Duration.ofSeconds(2)).block();
        } catch (WebClientResponseException.BadRequest e) {
            throw new InsufficientFundsException(e.getResponseBodyAsString());   // fixes the 500 from Phase 2 §11
        }
    }
}
```
A full payment example, `CardGatewayAdapter` translating `BigDecimal` to cents and SDK exceptions to results, is in [PaymentLld.java](lld/PaymentLld.java).

**When not to.** Wrapping a library "just in case" you'll switch someday. Do it when the third-party API leaks into business code, or when you need a seam for tests.

---

## 8. Decorator

**Concept.** Wrap an object in another object with the **same interface** that adds behaviour before or after delegating. Wrappers can be stacked.
**Analogy.** Coffee + milk + sugar. Each addition wraps the previous drink, and it's still "a coffee".

**In OrderFlow: NOT IMPLEMENTED in application code.** The nearest thing is **framework-provided proxies**: Spring wraps `OrderService` in a proxy that opens and commits a transaction around `place()`. That is the Proxy pattern, which is structurally almost identical to Decorator. The difference is intent: a Proxy controls access; a Decorator adds behaviour.

**PROPOSED for OrderFlow:** add retries and metrics to wallet calls without touching `HttpWalletClient`:
```java
class RetryingWalletClient implements WalletClient {
    private final WalletClient delegate;
    public void reserve(...) { for (int i = 1; ; i++) try { delegate.reserve(...); return; }
                               catch (WalletUnavailableException e) { if (i == 3) throw e; backoff(i); } }
}
class MeteredWalletClient implements WalletClient { ... timer.record(() -> delegate.reserve(...)); }
WalletClient client = new MeteredWalletClient(new RetryingWalletClient(new HttpWalletClient(webClient)));
```
Tested equivalent: `RetryingSender` in [NotificationLld.java](lld/NotificationLld.java).

**Warning specific to OrderFlow.** Retrying `reserve` is only safe because the wallet rejects a second reservation for the same `orderId` (unique `balance_reservations.order_id`). Retrying non-idempotent calls creates duplicates.

---

## 9. Repository

**Concept.** A collection-like interface for loading and saving domain objects that hides SQL.
**Analogy.** A library desk. You ask for a book by title; you never walk the stacks.

**In OrderFlow: IMPLEMENTED (9 repositories).**
| Repository | Notable methods |
|---|---|
| `OrderRepository` | `findByUserIdAndStatusIn`, `findByUserIdOrderByCreatedAtDesc` (derived queries) |
| `IdempotencyKeyRepository` | `findByUserIdAndKey` |
| `WalletRepository` | `@Lock(PESSIMISTIC_WRITE) @Query lockByUserIdAndAsset` (a custom JPQL query with a row lock) |
| `TradeRepository` | `findTop100BySymbolOrderByExecutedAtDesc` (adds a LIMIT) |
| `BalanceReservationRepository`, `UserAccountRepository`, `RefreshTokenRepository`, `OrderEventRepository`, `WalletTransactionRepository` | simple finders / CRUD |

**Why it matters.** `WalletService` reads as business logic: "lock the wallet, check funds, move the amount". The `SELECT … FOR UPDATE` lives in one annotated method.

**Trade-offs and gotchas from this codebase:**
- Every repository extends `JpaRepository`, which exposes `deleteAll()` and more. A narrower `Repository<T, ID>` with only the needed methods follows Interface Segregation.
- `save()` with a pre-assigned UUID runs `merge()`, which issues a SELECT and delays the INSERT until commit. That delay causes finding #10 (Phase 3 §0).
- Spring Data derived queries are great for simple filters. They get unreadable for complex ones, so switch to `@Query`.

---

## 10. Dependency Injection

**Concept.** Objects receive what they need from outside instead of creating it.
**Analogy.** A chef receives ingredients from the supplier. The chef doesn't run the farm.

**In OrderFlow: IMPLEMENTED (constructor injection everywhere).** The full discussion is in Phase 2 §4. The key facts:
- No field `@Autowired`. All dependencies are `final`.
- `common` has no Spring annotations. Services wire `JwtTokenService` with `@Bean` methods, so the library stays framework-independent.
- Configuration values arrive through `@Value("${wallet.service.url:http://localhost:8082}")`.

**DI vs. the Dependency Inversion Principle (interviewers mix these up):** DI is the *mechanism* (who creates and passes objects). DIP is the *design rule* (depend on abstractions). OrderFlow uses DI everywhere, but follows DIP only partly: `PasswordEncoder` is an abstraction, while `WebClient` and `KafkaTemplate` are concrete.

---

## 11. Chain of Responsibility

**Concept.** A request passes along a chain of handlers. Each handler processes it, passes it on, or stops it.
**Analogy.** Airport security: check-in, then ID check, then baggage scan, then boarding. Any step can turn you away.

**In OrderFlow: IMPLEMENTED (framework-provided).**
- The gateway's `jwtWebFilter` is a link in the reactive filter chain. It does its work and calls `chain.filter(exchange)` to pass the request on:
  ```java
  return chain.filter(exchange).contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth));
  ```
- Spring Security's `SecurityWebFilterChain` runs CSRF (disabled), then authentication, then authorization (`/auth/**` permitted, everything else authenticated). The Spring Cloud Gateway `RequestRateLimiter` filter is another link.

**PROPOSED for the domain.** `OrderService.validate` is one method with three `if`s. Making each rule its own class means new rules (min notional, tick size, symbol whitelist, max open orders) are added without editing existing code:
```java
interface OrderRule { void check(PlaceOrderRequest r); }
List<OrderRule> rules = List.of(new SymbolFormatRule(), new LimitNeedsPriceRule(), new MarketBuyGuardRule(), new TickSizeRule());
rules.forEach(rule -> rule.check(request));
```
Tested in [OrderMatchingLld.java](lld/OrderMatchingLld.java). A list of handlers is the modern form of the chain. The classic form links each handler to a `next` handler and lets any handler stop the chain.

**Trade-off.** Harder to see the whole validation at a glance. Rule order can matter.

---

## 12. State

**Concept.** An object's behaviour depends on its state. Each state is its own class, and the state object decides which transitions are allowed.
**Analogy.** A traffic light. "Go" means something different in red than in green, and red can't jump straight to yellow.

**In OrderFlow: NOT IMPLEMENTED.** `OrderStatus` is an enum, and `OrderService.applyStatus` assigns whatever the event says:
```java
order.setStatus(event.status());              // FILLED -> NEW would be accepted
order.setFilledQuantity(event.filledQuantity());
```
Missing guards: no terminal-state protection, no overfill check, no duplicate-event check, no ordering check. `BalanceReservation` has the same issue: `consumeReservation` never checks `status == RESERVED`, which is part of finding #3.

**The legal lifecycle (what State should enforce):**
```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> PARTIALLY_FILLED: fill < qty
    NEW --> FILLED: fill = qty
    NEW --> CANCELLED: cancel / market remainder / self-trade
    NEW --> REJECTED: validation or funds failure
    PARTIALLY_FILLED --> PARTIALLY_FILLED: fill
    PARTIALLY_FILLED --> FILLED: final fill
    PARTIALLY_FILLED --> CANCELLED: cancel remainder
    FILLED --> [*]
    CANCELLED --> [*]
    REJECTED --> [*]
```
**PROPOSED (implemented and tested in [OrderStatusLld.java](lld/OrderStatusLld.java)).** `OrderState` interface; `NEW` and `PARTIALLY_FILLED` share an `ActiveState` base; terminal states throw on every action; the context ignores duplicate `eventId`s and stale sequence numbers.

**A lighter alternative an interviewer will accept** is an enum transition table:
```java
enum OrderStatus {
    NEW, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED;
    private static final Map<OrderStatus, Set<OrderStatus>> NEXT = Map.of(
        NEW, EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED),
        PARTIALLY_FILLED, EnumSet.of(PARTIALLY_FILLED, FILLED, CANCELLED),
        FILLED, EnumSet.noneOf(OrderStatus.class), CANCELLED, EnumSet.noneOf(OrderStatus.class), REJECTED, EnumSet.noneOf(OrderStatus.class));
    public boolean canMoveTo(OrderStatus next) { return NEXT.get(this).contains(next); }
}
```
**Choose:** an enum table when states differ only in *which transitions are allowed*; State classes when states differ in *behaviour* (what fill or cancel actually does).

---

## 13. Template Method

**Concept.** A base class defines the fixed skeleton of an algorithm (usually a `final` method). Subclasses fill in specific steps.
**Analogy.** A recipe card: "1. preheat, 2. ___ prepare filling ___, 3. bake 30 min". Each pie fills in step 2.

**In OrderFlow: NOT IMPLEMENTED.** Note: `KafkaTemplate` and `JdbcTemplate` are **not** the GoF Template Method. They're helper classes that take callbacks. Saying "OrderFlow uses Template Method because of KafkaTemplate" is a red flag for a good interviewer.

**PROPOSED, and it fixes a real problem.** Five Kafka consumers each handle (or ignore) duplicates and errors in their own way: `TradeService` checks `existsById`, `OrderService.applyStatus` doesn't dedupe at all, and wallet consumers rely on business checks. A template makes the dedupe skeleton identical everywhere:
```java
public abstract class IdempotentEventHandler<E> {
    private final ProcessedEventRepository processed;            // table: (consumer, event_id) PRIMARY KEY

    @Transactional
    public final void handle(E event) {                           // final = the skeleton cannot be changed
        if (!processed.tryInsert(consumerName(), eventId(event))) return;   // duplicate -> skip
        process(event);                                           // same transaction as the dedupe row
    }
    protected abstract UUID eventId(E event);
    protected abstract String consumerName();
    protected abstract void process(E event);
}
class TradeSettlementHandler extends IdempotentEventHandler<TradeExecutedEvent> { ... applyTrade ... }
```
(One caveat: Spring's `@Transactional` on a `final` method doesn't work with CGLIB proxies. In real code, put `@Transactional` on the calling bean, or use `TransactionTemplate` inside `handle`. Interviewers love this follow-up.)

**Trade-off.** It relies on inheritance (one base class per hierarchy). The composition alternative is a generic `IdempotencyGuard.run(eventId, () -> process(e))`, which is often preferred in modern Java.

---

## How to talk about patterns in an interview

1. **Start with the problem, not the pattern.** "Order types were `if` branches inside `OrderBook`; adding IOC meant editing matching code, so I'd pull out a `MatchPolicy` strategy."
2. **Separate written from used.** "We *use* the builder from jjwt; I didn't write a builder."
3. **Give the cost.** "Kafka pub-sub decoupled the engine from consumers, but lost cross-topic ordering, which caused a settlement race."
4. **Don't force patterns.** Abstract Factory isn't justified here, and saying so earns credit.
