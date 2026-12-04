# DSA in OrderFlow: What's Actually There, and What to Practise

Labels: **IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED**. Nothing here claims a data structure that isn't in the code.

The practice solutions are in [`docs/dsa/DsaPractice.java`](dsa/DsaPractice.java). Run them with `java docs/dsa/DsaPractice.java` (Java 17+). Last run: `DsaPractice: all 27 checks passed`.

---

## A. Data structures and algorithms actually in the repository

### A1. `TreeMap<BigDecimal, ArrayDeque<BookOrder>>`: the order book (IMPLEMENTED)

**Where:** [OrderBook.java](../matching-engine-service/src/main/java/com/example/trading/matching/book/OrderBook.java)
```java
private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> bids = new TreeMap<>(Comparator.reverseOrder());
private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> asks = new TreeMap<>();
```

**Underlying structure.** `TreeMap` is a **red-black tree**, a self-balancing binary search tree that stays sorted by key and keeps its height at O(log n).

**Analogy.** A cinema queue board sorted by ticket price. Each price has its own line of people, served first-come-first-served.

**Why it was chosen.** The engine needs two things constantly:
1. **The best price:** the highest bid or the lowest ask. With `reverseOrder()` for bids, "best" is always `firstKey()` on both sides, so one piece of code handles both.
2. **Ordered iteration:** for the depth snapshot (top 10 levels) and for walking several price levels during one large order.

**Complexity (P = number of distinct price levels):**
| Operation used | Where | Time |
|---|---|---|
| `firstKey()`, `firstEntry()` | best price in the matching loop | **O(log P)**: walks down the left spine. *The README says O(1), which is wrong for `TreeMap`.* |
| `pollFirstEntry()` | remove an emptied best level | O(log P) |
| `computeIfAbsent(price, …)` | rest a new order | O(log P) |
| `get(price)`, `remove(price)` | cancel | O(log P) |
| `entrySet().stream().limit(10)` | depth snapshot | O(log P + 10) to reach the first 10 |
| **Space** | | O(P + N), where N is the number of resting orders |

**Alternatives:**
| Alternative | Best price | Insert | Cancel | Why not chosen |
|---|---|---|---|---|
| `PriorityQueue` (binary heap) | O(1) peek | O(log n) | **O(n)** remove of an arbitrary item | Cancels are frequent. The README says exactly this: stale heap entries need "lazy deletion". |
| Sorted array of prices | O(1) | O(P) shift | O(P) | Inserting new levels is slow |
| Array indexed by price tick (a "price ladder") | O(1) with a best-pointer | O(1) | O(1) | Needs a bounded price range and integer ticks. Real exchanges use it; PROPOSED for extreme latency. |
| `ConcurrentSkipListMap` | O(log P) | O(log P) | O(log P) | Lock-free sorted map. Unnecessary, because the book is already single-writer and `synchronized`. |

### A2. `ArrayDeque<BookOrder>`: FIFO per price level (IMPLEMENTED)

**Why.** Time priority means the first order in is the first filled. A queue gives exactly that.
| Operation | Where | Time |
|---|---|---|
| `addLast` | rest an order | O(1) amortized |
| `peekFirst`, `removeFirst` | match against the oldest | O(1) |
| iterate + `iterator.remove()` | `cancel` | **O(k)** to find it (k = orders at that price), plus O(k) to shift elements, since `ArrayDeque` is a circular array |

`ArrayDeque` beats `LinkedList` for queue work: contiguous memory, no per-node allocation, better CPU cache behaviour.

**Optimization (PROPOSED, implemented in [OrderMatchingLld.java](lld/OrderMatchingLld.java)):** use `LinkedHashMap<orderId, Order>` per level. It keeps insertion order (FIFO) **and** removes by key in O(1). Production engines use an intrusive doubly linked list, where each order holds `prev`/`next` pointers and the index maps orderId → node.

### A3. `HashMap<UUID, RestingOrderLocation> orderIndex` (IMPLEMENTED)

Maps orderId to (price, side), so `cancel` finds the right price level without searching every level. O(1) average `get`/`put`/`remove`. A `HashMap` uses an array of buckets indexed by `hash(key)`; since Java 8, a bucket with many collisions turns into a small tree, so the worst case is O(log n), not O(n).
**Limitation:** it stores only the *level*, not the *position*, so cancel still scans the deque (A2).

### A4. `ConcurrentHashMap<String, OrderBook> books` (IMPLEMENTED)

One book per symbol (the Multiton pattern). `computeIfAbsent` is **atomic**, so two threads seeing a new symbol at the same moment can't create two books. Reads don't lock; writes lock only the affected bucket. A plain `HashMap` here could corrupt its internal structure under concurrent writes.
Also used in `MarketDataService` for `depth`, `tickers` and `recentTrades`.

### A5. `ConcurrentLinkedDeque<TradeExecutedEvent>`: last 100 trades (IMPLEMENTED)

**Where:** `MarketDataService.onTrade`. It's a **lock-free doubly linked list**. `addFirst` puts the newest at the front; `pollLast` drops the oldest.
```java
trades.addFirst(event);
while (trades.size() > 100) trades.pollLast();
```
**Gotcha worth raising:** `ConcurrentLinkedDeque.size()` is **O(n)**. It walks the whole list, because a lock-free structure can't keep an exact counter cheaply. Here n ≈ 100, so it's cheap, but it runs on every trade.
**Optimization (PROPOSED):** a fixed-size ring buffer (an array of 100 plus a write index), or an `AtomicInteger` counter alongside. Reads use `List.copyOf(deque)`: O(n) copy, a consistent snapshot.

### A6. Greedy algorithm: the matching loop itself (IMPLEMENTED)

`OrderBook.add` always consumes the **best available price first**, then the oldest order at that price. That's a greedy choice: at each step, take the locally best option. For the taker (the incoming order) it's optimal: no other fill sequence gives a better average price. The exchange's fairness rule (price-time priority) is defined to be exactly this greedy order.
Complexity of one `add`: **O((L + 1) · log P + F + D)**, where L = price levels emptied, F = fills, D = depth snapshot cost (A7).

### A7. Streams with a reduction: depth snapshot (IMPLEMENTED)

```java
book.entrySet().stream().limit(maxLevels)
    .map(e -> new PriceLevel(e.getKey(), e.getValue().stream().map(BookOrder::remainingQuantity).reduce(BigDecimal.ZERO, BigDecimal::add)))
```
O(Σ k_i) over the top 10 levels: it re-sums every order at those levels **on every order submission**.
**Optimization (PROPOSED):** keep a running `totalQuantity` per level, updated on add, fill and cancel. The snapshot then costs O(10). Also publish only the levels that changed, not all 10 each time.

### A8. Strings and regex (IMPLEMENTED)

| Code | DSA note |
|---|---|
| `request.symbol().matches("[A-Z0-9]{2,12}-[A-Z0-9]{2,12}")` in `OrderService.validate` | `String.matches` **compiles the regex on every call**. PROPOSED: `private static final Pattern SYMBOL = Pattern.compile(...)`. |
| `symbol.split("-")[0]` / `[1]` in `OrderService` and `WalletService` | `split` with a single-character non-regex separator takes a fast path. Duplicated in two services; a `Symbol` value object would parse once. |
| `HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(...))` in `AuthService` | **Cryptographic hashing**: a one-way function, so a DB leak doesn't reveal refresh tokens. |
| `BCryptPasswordEncoder(12)` | A deliberately **slow** salted hash (2¹² rounds), the opposite goal of a hash table's hash function. |

### A9. Hashing for partitioning (IMPLEMENTED, Kafka-provided)

`kafkaTemplate.send(topic, symbol, event)`: Kafka's default partitioner computes `murmur2(key) % 12` to choose the partition. Same symbol, same partition, so per-symbol order is preserved. That's the whole concurrency design (Phase 2 §14), and it rests on a hash function.

### A10. Indexes = B+ trees (IMPLEMENTED in MySQL, not Java)

Every `create index …` in the Flyway migrations builds an InnoDB **B+ tree**: O(log n) search, sorted leaves for range scans.
`findTop100BySymbolOrderByExecutedAtDesc` uses `idx_trades_symbol_time (symbol, executed_at desc)`: a seek to `symbol`, then reading 100 leaf entries already in order, with no sort. Phase 6 goes deeper.

### A11. `Collectors.toMap` with a merge function (IMPLEMENTED)

`GlobalExceptionHandler.validation`: `toMap(FieldError::getField, FieldError::getDefaultMessage, (left, right) -> left)`. The merge function handles duplicate keys (two errors on one field) by keeping the first. Without it, `toMap` throws `IllegalStateException`. A good small detail to mention.

### A12. Token bucket rate limiting (IMPLEMENTED, Spring Cloud Gateway + Redis)

`redis-rate-limiter.replenishRate: 100`, `burstCapacity: 200`. The **token bucket** algorithm: a bucket holds up to 200 tokens and refills at 100 per second; each request takes one token. It runs as a Lua script in Redis, so it's atomic across gateway instances. It's an algorithm, but you configured it rather than wrote it, so say so.

---

## B. What is NOT in the repository (don't claim these)

| Concept | Present? | Note |
|---|---|---|
| Recursion | **NOT IMPLEMENTED** | No recursive method in the codebase |
| Dynamic programming | **NOT IMPLEMENTED** | — |
| Graphs / BFS / DFS | **NOT IMPLEMENTED** in code | The service dependency graph exists only in `docker-compose.yml` |
| Heap / `PriorityQueue` | **NOT IMPLEMENTED** | Considered and rejected for the order book (README §5) |
| Binary search (hand-written) | **NOT IMPLEMENTED** | Search happens inside `TreeMap` and B+ tree indexes |
| Stack | **NOT IMPLEMENTED** | — |
| Sorting (in Java) | **NOT IMPLEMENTED** as an algorithm | Ordering comes from `TreeMap` comparators and SQL `ORDER BY` |
| Sliding window / two pointers | **NOT IMPLEMENTED** | The matching loop is *conceptually* two pointers over two sorted sides (see P10) |
| Linked list (hand-written) | **NOT IMPLEMENTED** | Only the JDK's `ConcurrentLinkedDeque` |

**Interview line:** "The project's DSA is concentrated in the matching engine: a red-black tree of FIFO queues plus a hash index, with greedy price-time matching. Everything else is hash maps and database indexes. I practised the other categories separately, using problems from the same domain."

---

## C. Complexity cheat-sheet for the key methods

| Method | Time | Space | Bottleneck |
|---|---|---|---|
| `OrderBook.add` | O((L+1) log P + F + Σk over the top 10 levels) | O(F) events | depth recomputed every call |
| `OrderBook.cancel` | O(log P + k) | O(1) | linear scan of the level |
| `OrderBook.depth(10)` | O(log P + Σk over 10 levels) | O(10) | re-summing |
| `MatchingEngineService.accept` | `add` + O(1) map lookup | — | Kafka sends (async) |
| `MarketDataService.onTrade` | O(n) where n ≤ ~101 | O(100) per symbol | `size()` walk |
| `OrderService.place` | O(1) CPU; dominated by **I/O** (3 SELECTs, 3 INSERTs, 1 HTTP call, 1 Kafka send) | — | network, DB connection held during HTTP |
| `WalletService.applyTrade` | O(1) CPU; 4 locked SELECTs + 2 reservation reads + 6+ writes | — | row-lock contention, deadlock risk |
| `TradeService.userHistory` | DB: OR across two indexes + sort, **unbounded** result | O(result) | no pagination |

**Lesson for interviews:** in backend code, Big-O of the Java code rarely matters. **The number of round trips (DB, HTTP, Kafka) and how long locks are held** dominate. Only the matching engine is CPU-bound, and that's where the data-structure choices matter.

---

## D. Practice set (23 problems, all solved and tested)

The method names below are in `DsaPractice.java`. Problem numbers like LC 1 refer to LeetCode. Try each one yourself **before** reading the solution.

### HashMap
| # | Problem | OrderFlow link | Idea | Time / Space |
|---|---|---|---|---|
| P1 | Two Sum (LC 1) `twoSum` | Find two order sizes summing to a target | Store value → index; for each x look up `target − x` | O(n) / O(n) |
| P2 | LRU Cache (LC 146) `LruCache` | Bounded cache of idempotency keys or recent prices | HashMap for O(1) find + doubly linked list for O(1) move-to-front and evict-tail; sentinel head/tail remove null checks | O(1) / O(cap) |
| P3 | Net position per user (custom) `netPositions` | `wallet_transactions` is the same idea: sum signed deltas per user | `Map.merge(user, ±qty, Long::sum)` | O(t) / O(u) |

**P2 follow-ups:** "Why not `LinkedHashMap(accessOrder=true)` with `removeEldestEntry`?" That's acceptable in real code; interviewers want to see you build it. "Make it thread-safe?" Wrap it in a lock (simple), or shard by key.

### Sorting
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P4 | Merge Intervals (LC 56) `mergeIntervals` | Merge overlapping trading halts or maintenance windows | Sort by start; extend the last interval or start a new one | O(n log n) |
| P5 | Price-time priority sort (custom) `priceTimePriority` | **Exactly OrderBook's ordering rule** | `Comparator.comparingLong(price)` (reversed for bids) `.thenComparingLong(timestamp)` | O(n log n) |

**P5 point:** `List.sort` is a **stable** merge sort (TimSort), so equal keys keep their original order. `Arrays.sort(int[])` is a dual-pivot quicksort and **not stable**, which doesn't matter for primitives.

### Binary search
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P6 | Search Insert Position (LC 35) `searchInsert` | Where a new price level goes in a sorted array ladder | Lower-bound search on `[lo, hi)`; `mid = lo + (hi − lo)/2` avoids overflow | O(log n) |
| P7 | Ship Within D Days (LC 1011) `minBatchCapacity` | Smallest settlement batch size so trades settle in D batches | **Binary search on the answer**: is capacity c feasible? That's monotonic, so search the c range `[max, sum]` | O(n log Σ) |

### Sliding window
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P8 | Moving Average (LC 346) `MovingAverage` | Ticker average of the last N trade prices | Queue + running sum: add the new value, subtract the one that falls out | O(1) per update |
| P9 | Sliding Window Maximum (LC 239) `maxSlidingWindow` | Highest price over the last k trades | **Monotonic deque** of indices with decreasing values; the front is the max; drop indices that left the window | O(n) total |

### Two pointers
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P10 | Crossed volume of two sorted books (custom) `crossedVolume` | **This is `OrderBook.add` for a batch auction:** bids sorted desc, asks sorted asc | Pointer i on bids, j on asks; while `bid[i] ≥ ask[j]`, match `min(qty)`, advance whichever side is exhausted | O(b + a) |
| P11 | Merge two sorted streams (LC 88) `mergeSorted` | Merge trade feeds from two partitions by timestamp | Standard merge; `<=` keeps it stable | O(a + b) |

### Stack and queue
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P12 | Online Stock Span (LC 901) `StockSpanner` | Days the price has been ≤ today | **Monotonic stack** of (price, span); pop and absorb smaller prices | amortized O(1) |
| P13 | Number of Recent Calls (LC 933) `RecentCounter` | A **sliding-log rate limiter**; compare with the gateway's token bucket | Queue of timestamps; drop those older than t − 3000 | amortized O(1) |

**P13 follow-up:** "Sliding log vs. token bucket?" A sliding log is exact but stores every request (O(requests) memory). A token bucket stores 2 numbers per user and allows bursts. That's why the gateway uses it.

### Trees (TreeMap: the same red-black tree as OrderBook)
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P14 | Stock Price Fluctuation (LC 2034) `StockPrice` | A ticker whose past prices can be **corrected** | `HashMap` time → price + `TreeMap` price → count; on correction decrement the old price's count; max = `lastKey()`, min = `firstKey()` | O(log n) per update |
| P15 | My Calendar I (LC 729) `MyCalendar` | Book maintenance windows without overlap | `floorEntry(start)` and `ceilingKey(start)` are the only possible conflicts | O(log n) |

**P14 alternative:** two heaps with lazy deletion (pop the top while it's stale). The same trade-off the README describes for the order book.

### Graphs
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P16 | Topological sort, Kahn (LC 207/210) `startupOrder` | **Service start order from `docker-compose.yml` `depends_on`**; a cycle = **deadlock** in a DB wait-for graph | In-degree counts; a queue of zero-in-degree nodes; if not all nodes are output, there's a cycle | O(V + E) |
| P17 | Evaluate Division (LC 399) `convert` | **Currency conversion:** BTC-USD = 65000 and ETH-BTC = 0.05 give ETH-USD = 3250 | Weighted graph with an edge a→b of weight r and b→a of 1/r; DFS multiplies weights along the path | O(V + E) per query |

**P16 follow-up:** "How does MySQL resolve the `applyTrade` deadlock?" InnoDB builds the wait-for graph, finds the cycle (this exact algorithm), and rolls back the cheaper transaction. Your app sees `CannotAcquireLockException` and should retry.
**P17 follow-up:** "Best conversion rate through any path (arbitrage)?" Take −log of the weights; a negative cycle means arbitrage. Bellman-Ford.

### Heap
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P18 | Orders in the Backlog (LC 1801) `backlog` | **A complete matching engine built on heaps.** Compare it line by line with `OrderBook.add` | Max-heap of buys, min-heap of sells; an incoming order consumes the opposite heap's top while the prices cross; the remainder is pushed | O(n log n) |
| P19 | Top K Frequent (LC 347) `topKSymbols` | Most-traded symbols for a dashboard | Count with a HashMap; keep a **min-heap of size k** | O(n log k) |

**P18 discussion (very likely asked):** "LC 1801 uses heaps and OrderFlow uses TreeMap. Why?" LC 1801 has no **cancel** and no **time priority within a price**. Add cancel and the heap needs O(n) removal or lazy deletion. Add FIFO within a price and you need a queue per price, which is a TreeMap of queues. That's exactly OrderFlow's design.

### Greedy and dynamic programming
| # | Problem | Link | Idea | Time |
|---|---|---|---|---|
| P20 | Best Time to Buy/Sell (LC 121) `maxProfitOnce` | Trading | **Greedy:** track the min so far; profit = price − min | O(n) / O(1) |
| P21 | With Transaction Fee (LC 714) `maxProfitWithFee` | Exchange fees on each trade | **State DP:** `cash = max(cash, hold + p − fee)`, `hold = max(hold, cash − p)` | O(n) / O(1) |
| P22 | Coin Change (LC 322) `minLots` | Fewest fixed lot sizes to fill a quantity exactly | `dp[q] = min(dp[q − lot] + 1)` | O(q · lots) |
| P23 | Greedy vs. DP counter-example `greedyLots` | When is greedy *wrong*? | Lots {1,3,4}, quantity 6: greedy picks 4+1+1 = 3 lots, DP finds 3+3 = 2 | — |

**P23 is the conceptual pair to A6.** Greedy is correct for price-time matching because the rule *defines* the best order. Greedy is **not** correct for coin change because an early large pick can block a better total. Proving or disproving greedy is a classic follow-up.

---

## E. How to bring DSA into project answers

1. "The matching engine is a **red-black tree keyed by price, of FIFO queues**, plus a hash index for cancels. Best price is O(log P), a fill is O(1), cancel is O(log P + k)."
2. "I'd improve cancel to O(1) with an intrusive linked list per level, and depth to O(levels) by keeping a running total per level."
3. "We rejected a heap because cancels would be O(n). LeetCode 1801 shows the heap version, which works only because it has no cancels."
4. "Concurrency uses **hashing**: Kafka hashes the symbol to a partition, so one thread owns each book."
