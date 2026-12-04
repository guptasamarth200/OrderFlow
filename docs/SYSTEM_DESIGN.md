# System Design and Scalability: Evolving OrderFlow

Labels: **IMPLEMENTED** · **PARTIALLY IMPLEMENTED** · **NOT IMPLEMENTED** · **PROPOSED**.
Rule for interviews: say "the project has X" only for IMPLEMENTED. Everything else is "I would add".

---

## 0. Where OrderFlow is today (honest inventory)

| Capability | Status | Evidence |
|---|---|---|
| Microservices (9 apps + shared lib) | IMPLEMENTED | root `pom.xml` modules |
| API gateway with routing | IMPLEMENTED | `api-gateway/application.yml` routes `lb://…` |
| Service discovery (Eureka) + client-side load balancing | IMPLEMENTED for gateway → services | `lb://order-service` |
| Load balancing for **order → wallet** | ❌ NOT IMPLEMENTED | `OrderService` uses a fixed `WALLET_SERVICE_URL`; the `WebClient.Builder` isn't `@LoadBalanced`, so it **bypasses Eureka** |
| Centralized config (Config Server) | PARTIALLY | Only `discovery-server` and `api-gateway` get `CONFIG_SERVER_URL` in compose; the others fall back to `localhost:8888` (`optional:`) and **silently skip it** |
| Kafka event backbone, 12 partitions, keyed by symbol | IMPLEMENTED | `KafkaTopicConfig`, `TopicNames` |
| Kafka HA | ❌ | 1 broker, replication factor 1, Zookeeper mode |
| Redis | IMPLEMENTED for rate limiting only | gateway `RequestRateLimiter` |
| Caching of data | ❌ (market-data's in-memory maps are a read model, not a cache) | — |
| DB per service, MySQL 8.4 | IMPLEMENTED | 4 MySQL containers |
| DB replication / sharding | ❌ | single instances |
| JWT at gateway | IMPLEMENTED, **but likely mis-ordered** (finding #14 below) | `GatewaySecurityConfig` |
| Authorization (resource ownership) | ❌ | finding #1 |
| Metrics (Micrometer → Prometheus → Grafana) | PARTIALLY | 8 scrape targets; the engine and notification have no web server; Grafana has 1 panel |
| Distributed tracing (Zipkin) | PARTIALLY | Libraries in 5 of 8 services; `ZIPKIN_ENDPOINT` never set in compose, so spans go to each container's own `localhost` *(verify)* |
| Centralized logging | ❌ | Log pattern includes `traceId`/`spanId` (config-repo), but logs stay in each container |
| Outbox / saga orchestration / 2PC | ❌ | — |
| Idempotency | PARTIALLY | Order API (sequential only), trade persistence. See §14. |
| Containerization | IMPLEMENTED | Multi-stage Dockerfiles; docker-compose |
| Kubernetes, autoscaling, CI/CD | ❌ | — |

### New findings from this phase (continuing the Phase 1–6 numbering)
| # | Finding | Confidence |
|---|---|---|
| **14** | `jwtWebFilter` is a plain `WebFilter` bean with no `@Order`, so it gets the lowest priority. Spring Security's filter chain runs at order −100, **before** it. Authorization (`anyExchange().authenticated()`) is evaluated before the JWT is parsed, so protected routes probably return **401 even with a valid token**. Fix: register it inside the security chain with `http.addFilterAt(jwtFilter, SecurityWebFiltersOrder.AUTHENTICATION)`, or use `oauth2ResourceServer().jwt()`. | Likely. **Verify with one curl** (README Step 7). |
| **15** | Config Server and Zipkin aren't wired for most containers (see table above), so tracing settings never reach most services | High (read from compose) |
| **16** | Order → wallet calls skip discovery, so a second wallet instance would never receive traffic from order-service | High |

---

## 1. Evolution roadmap

```mermaid
flowchart LR
    S0["Stage 0 — today<br/>docker-compose, 1 of everything,<br/>known correctness gaps"]
    S1["Stage 1 — correct<br/>outbox, ordering fixes, authz,<br/>idempotent consumers, DLQ everywhere"]
    S2["Stage 2 — reliable<br/>3-broker Kafka, DB primary+replica,<br/>engine snapshots + hot standby, observability"]
    S3["Stage 3 — scalable<br/>K8s + autoscaling, Redis read models,<br/>symbol sharding across engines, user-sharded DBs"]
    S4["Stage 4 — global<br/>multi-region read, DR region,<br/>regulatory audit, co-located engines"]
    S0 --> S1 --> S2 --> S3 --> S4
```
**The order matters.** Scaling a system that loses money (findings #3, #10) only loses money faster. Fix correctness before reliability, and reliability before scale. That's a strong answer to "what would you do first?".

---

## 2. Back-of-envelope sizing (practise saying this out loud)

Assume a mid-size exchange: **1M registered users, 100k daily active, 200 symbols.**
| Quantity | Estimate | Consequence |
|---|---|---|
| Orders | 100k users × 50 orders/day = 5M/day ≈ **60/s average**, peak ×20 ≈ **1,200/s** | One MySQL primary handles this easily *if* transactions are short |
| Hot symbol share | BTC-USD ≈ 40% of flow ≈ 500 orders/s at peak | One engine thread handles ~100k+ ops/s in memory. **The engine is not the bottleneck; I/O is.** |
| Trades | ~30% of orders execute ≈ 1.5M/day | `trades` grows ~0.5B rows/year → partition by time |
| Order row size | ~250 B (CHAR(36) IDs, DECIMAL(38,18)) + indexes ≈ 600 B | 5M/day × 600 B ≈ 3 GB/day for orders alone. Archive and partition. |
| Market-data readers | 100k clients polling every second = 100k req/s | **Polling doesn't scale.** Push over WebSocket/SSE from a Redis-backed fan-out (§5). |
| Kafka throughput | ~2k msgs/s across topics at peak | Trivial for Kafka. Partitions are chosen for **parallelism and ordering**, not throughput. |

**Lesson:** for this kind of system, latency and correctness are the hard parts, not raw volume.

---

## 3. Monolith vs. microservices

| | Modular monolith | Microservices (OrderFlow) |
|---|---|---|
| Place order + reserve funds | **One ACID transaction** | HTTP + two databases → dual-write problem (finding #2) |
| Deploy | One artifact | 9 artifacts, 4 DBs, Kafka, Eureka, Config |
| Scale | Whole app | Per service. The engine can scale differently from auth. |
| Failure isolation | One bug can take everything down | The engine can crash without taking auth down |
| Team scaling | Merge conflicts at ~30+ engineers | Teams own services |
| Debugging | Stack trace | Distributed tracing required |

**Honest recommendation for OrderFlow's size:** a **modular monolith** (orders + wallet in one process with one DB, so reservation and order creation are one transaction) **plus a separate matching engine** (it genuinely has different scaling, latency and state needs). That keeps the one boundary that pays for itself and removes the one that causes most of the correctness bugs.

**Interview line:** "Microservices are an organizational and scaling tool, not a default. In OrderFlow the order/wallet split created the dual-write problem. The engine split is justified because it's stateful, in-memory and latency-critical."

---

## 4. Load balancing and horizontal scaling

**Analogy.** A supermarket opens more checkout counters (horizontal scaling), and a staff member directs customers to the shortest queue (load balancer).

**Today:**
- Gateway → services: **client-side load balancing** through Eureka (`lb://`) using Spring Cloud LoadBalancer (round-robin). IMPLEMENTED.
- Client → gateway: one gateway on port 8080, with no load balancer in front. NOT IMPLEMENTED.
- Order → wallet: fixed URL, no balancing (finding #16).

**Which services can scale horizontally right now?**
| Service | Stateless? | Scale by adding instances? |
|---|---|---|
| api-gateway | Yes (rate-limit state is in Redis) | ✅ Put an L7 load balancer in front |
| auth-service | Yes (JWT; state in DB) | ✅ |
| order-service | HTTP: yes. Its Kafka consumer is partitioned by consumer group | ✅ (once order → wallet uses discovery) |
| wallet-service | Yes (DB row locks coordinate instances) | ✅ DB-bound |
| trade-service | Yes | ✅ |
| **market-data-service** | ❌ **In-memory state.** Each instance builds its own maps | ❌ All instances share the consumer groups `market-data-service-depth` / `-trades`, so Kafka splits the partitions between them. Each instance only knows **some symbols** and returns `null` or stale data for the rest. Fix: a unique group per instance (each gets every event), or move the state to Redis (§5). |
| **matching-engine-service** | ❌ **Authoritative in-memory state** | ⚠️ See §6. This is the hard problem. |
| notification-service | Yes | ✅ |

**Rule:** to scale horizontally, push state out of the process (DB, Redis, Kafka), or partition it so each instance owns a slice.

**Load balancing algorithms worth naming:** round-robin (default), least-connections (good for uneven request times), consistent hashing (sticky by key: route `symbol` to the same node), weighted.

---

## 5. Redis caching and read models (PROPOSED)

| Use | Pattern | Detail |
|---|---|---|
| **Market data** (depth, ticker, recent trades) | **Write-through read model**: the consumer writes to Redis; any instance reads | Fixes the market-data scaling bug (§4). Store depth as a hash per symbol; recent trades as a list with `LPUSH` + `LTRIM 0 99`. That's exactly today's 100-item deque, shared. |
| **Live push to clients** | Redis Pub/Sub or Kafka → WebSocket/SSE gateway | Replaces 100k polls per second with pushes (§2) |
| Symbol reference data | Cache-aside, long TTL | Read on every order |
| Session or JWT denylist (logout) | Redis set with TTL = token lifetime | Needed once `/auth/logout` exists |
| Idempotency keys (hot window) | `SET key value NX EX 86400` | A fast pre-check; the DB unique key stays the source of truth |
| Rate limiting | Already IMPLEMENTED | Token bucket via a Lua script |

**Never cache:** the wallet balance used to approve a reservation (Phase 6 §1.12).
**Failure mode to mention:** if Redis is down, Spring Cloud Gateway's `RedisRateLimiter` **fails open** (allows requests), so availability wins over protection. Know whether you'd want that.

---

## 6. Scaling the matching engine (the hard part; most interview value)

### 6.1 Why it's hard
The order book is the **authoritative state**, held in memory, and must be processed in **strict sequence per symbol**. You can't run two engines on one symbol and "load balance" them; they'd match differently.

### 6.2 Scale out by symbol (IMPLEMENTED in principle)
- Kafka key = symbol → partition = `murmur2(symbol) % 12` → each partition is owned by exactly one consumer in the group → **one engine thread per symbol**.
- Today: `concurrency: 6` in one instance. Start a second engine instance and Kafka **rebalances** partitions across the two.
- **But a rebalance is dangerous today.** When partition p moves from instance A to B, **B has an empty book** for those symbols (no state transfer, no replay). Resting orders silently vanish (finding #5 again).
- **Ceiling:** at most 12 parallel engines (one per partition). A single hot symbol can never use more than one thread. Real exchanges accept this; one core handles 1M+ simple operations per second.

### 6.3 High availability: active-passive with deterministic replay (PROPOSED)
```mermaid
flowchart LR
    K[(order-commands topic<br/>= the sequenced input log)] --> P[Primary engine<br/>owns partitions]
    K --> S[Hot standby<br/>replays same log, publishes nothing]
    P -->|events| OUT[(engine-events topic)]
    P -->|every N msgs| SNAP[(snapshot store:<br/>book + last offset)]
    S -.takes over on failure.-> OUT
```
What has to change for this to be correct:
1. **Determinism.** Today `OrderBook.add` uses `UUID.randomUUID()` and `Instant.now()` for trade IDs and timestamps, so replaying the same input produces **different** trade IDs, and downstream dedupe (`TradeService.existsById`) can't recognise them. Fix: derive IDs from the input, e.g. `tradeId = UUIDv5(partition, offset, fillIndex)`, and take time from the command, not the clock.
2. **Snapshots.** Periodically write (bids, asks, index, last offset) per symbol to a compacted topic or object store. On start: load the snapshot, then replay from `offset + 1`.
3. **Single active publisher.** Use Kafka transactions (`transactional.id` per partition owner, with read-process-write in one transaction, giving exactly-once) or a leader lease, so a zombie primary can't publish after failover.
4. **One command topic** (finding #4): creates and cancels share a partition, so replay order equals live order.

### 6.4 Latency notes (if the interviewer goes deep)
In-memory, single-threaded per symbol, no locks on the hot path (OrderFlow's `synchronized` is uncontended per symbol, so it's cheap). `BigDecimal` → `long` fixed-point ticks to avoid allocation. LMAX Disruptor-style ring buffers. Pre-allocated object pools. Kernel bypass. Mention these only as "how real exchanges go further". None is needed at OrderFlow's scale.

---

## 7. Message queues: Kafka vs. RabbitMQ

| | Kafka (OrderFlow uses it) | RabbitMQ |
|---|---|---|
| Model | **Distributed append-only log.** Consumers track their own offset. | **Broker queues.** Messages are deleted once acked. |
| Ordering | Per partition | Per queue (lost with competing consumers) |
| Replay | ✅ Re-read from any offset (key to engine recovery) | ❌ Gone after ack |
| Fan-out to many consumers | Many consumer groups read the same data independently (OrderFlow: 5 groups on `trade-executed`) | Exchanges + one queue per consumer |
| Routing flexibility | Topic + key only | Rich: direct, topic, headers exchanges |
| Throughput | Very high (sequential disk I/O, batching) | High, lower than Kafka |
| Per-message delay/priority | ❌ (not native) | ✅ priority queues, TTL + DLX |
| Ops complexity | Higher (brokers, partitions, ZooKeeper/KRaft) | Lower |

**Why Kafka is the right choice here:** per-symbol ordering through partition keys, **replay for engine recovery**, and multiple independent consumers of the same events. RabbitMQ would fit notification-service's job queue (priorities, delays), but one broker technology is simpler to operate.

**Kafka settings in OrderFlow worth knowing:**
| Setting | Where | Meaning |
|---|---|---|
| `acks: all` + `enable.idempotence: true` + `retries: 10` | order and engine producers | The broker confirms after all in-sync replicas write; no duplicates from producer retries. **With RF=1 there's only one replica**, so `acks=all` adds nothing until the cluster grows. |
| `enable-auto-commit: false`, `ack-mode: record` | all consumers | Offset committed after each record is processed → **at-least-once** delivery. A crash after processing but before commit means redelivery, so **consumers must be idempotent**. |
| `auto-offset-reset: earliest` | all consumers | A **new** consumer group starts from the beginning. It does **not** make the engine replay on restart once offsets are committed (finding #5). |
| `spring.json.add.type.headers: false` | producers | Consumers must be told the target type (`spring.json.value.default.type`). Notification-service isn't (finding #8). |

**Stage 2 Kafka:** 3 brokers, `replication.factor=3`, `min.insync.replicas=2`, KRaft mode (no ZooKeeper), and a schema registry (Avro/Protobuf) instead of untyped JSON.

---

## 8. Event-driven architecture

**Commands vs. events.** OrderFlow mixes both, correctly:
| Message | Kind | Meaning |
|---|---|---|
| `OrderCommand`, `CancelOrderCommand` | **Command** ("please do") | Exactly one handler (the engine); may be rejected |
| `TradeExecutedEvent`, `OrderStatusEvent`, `MarketDepthEvent` | **Event** ("this happened") | Any number of subscribers; can't be rejected, only reacted to |

**Choreography vs. orchestration**
| | Choreography (OrderFlow today) | Orchestration (PROPOSED for the order lifecycle) |
|---|---|---|
| How | Each service reacts to events on its own | A coordinator (saga orchestrator) tells each service what to do next |
| OrderFlow example | Wallet independently reacts to `trade-executed` and `order-status-updated` | `OrderSaga`: PENDING → reserve → ACCEPTED → … → on failure call `release` |
| Pros | Loose coupling, no central component | The flow is visible in one place; easy compensations and timeouts |
| Cons | **The overall flow exists nowhere in code**; cross-topic ordering bugs (finding #3) | The orchestrator becomes critical; more coupling |

**Event design rules OrderFlow partly follows:**
- events are immutable records (✅)
- events carry an ID (✅ except `MarketDepthEvent`)
- events need a **per-entity sequence** (❌; Phase 4 `OrderStatusLld`)
- events need a **schema version** (❌)

---

## 9. Database replication

**Analogy.** A teacher (the primary) writes on the board, and students (replicas) copy it a moment later.

**PROPOSED:** MySQL primary + async read replicas per service DB. Writes and **locking reads** (`FOR UPDATE`) always go to the primary. History queries (`/orders/history`, `/trades/user/{id}`) can go to replicas.
**The catch: replication lag breaks read-your-writes.** A user places an order (write to primary) and immediately calls `GET /orders/open`. If that read hits a replica 200 ms behind, the order is missing.
Fixes: route a user's reads to the primary for N seconds after they write · or read from a replica only if it has caught up to the user's last write position (GTID) · or show the result from the write response (the client already has the `OrderResponse`).
**Failover:** semi-synchronous replication (wait for at least one replica to acknowledge) narrows the data-loss window. Managed options include AWS RDS/Aurora Multi-AZ.

---

## 10. Database sharding

**Analogy.** One library can't hold every book, so you split by surname: A–M in building 1, N–Z in building 2. Choosing the split key is the whole game.

| Data | Shard key | Why | Hard part |
|---|---|---|---|
| `orders`, `idempotency_keys`, `order_events` | `user_id` | All per-user queries (`open`, `history`) hit one shard | Engine status events must be routed to the right shard (a `user_id` field is in the event ✅) |
| `wallets`, `balance_reservations`, `wallet_transactions` | `user_id` | Reservation is single-user | **`applyTrade` touches buyer AND seller**, possibly on two shards, so it's **no longer one ACID transaction** |
| `trades` | time (range partitioning) + `symbol` | Queries are "recent trades for a symbol" | Per-user history needs a secondary index table keyed by user |

**Solving the cross-shard trade settlement (the key insight):** split settlement into **two independent, idempotent per-user legs**. The buyer leg (consume quote reservation, credit base) and the seller leg run on their own shards, each deduplicated by `(tradeId, leg)`. Global consistency is then **eventual**, and conservation is verified by reconciliation (Phase 6, I3). This is how real exchanges and banks settle.

**Before sharding:** vertical scaling, read replicas, time-partitioning (`PARTITION BY RANGE (executed_at)`), and archiving old data come first. Shard last; it's very hard to undo.

---

## 11. Rate limiting

**Today (IMPLEMENTED):** Spring Cloud Gateway `RequestRateLimiter`, Redis **token bucket**, `replenishRate: 100`/s, `burstCapacity: 200`, keyed by the JWT subject or else the client IP (`RateLimitConfig`). Applied to **all** routes equally (`default-filters`). Excess requests get **HTTP 429** with `X-RateLimit-*` headers.

| Algorithm | Idea | Pros / cons |
|---|---|---|
| **Token bucket** (used) | Bucket of N tokens refilled at rate r; each request takes one | Allows bursts; 2 numbers per key |
| Leaky bucket | Requests drain at a fixed rate | Smooth output; queues add latency |
| Fixed window counter | Count per minute | Simple; double burst at window edges |
| Sliding log | Store every timestamp | Exact; memory-heavy (DSA P13) |
| Sliding window counter | Weighted current + previous window | Good approximation, cheap |

**PROPOSED improvements:**
- **per-route limits:** `/auth/login` strict (e.g. 5/min per IP + per email: brute force, and BCrypt-12 is CPU-expensive, so login is a DoS vector); `/orders` per user and per symbol; reads looser
- per-tier limits (market makers)
- decide **fail-open vs. fail-closed** consciously
- the engine also needs **business** throttles (max open orders per user, max order rate), because rate limits at the gateway don't protect against expensive-but-allowed patterns

---

## 12. API security

| Area | Today | Proposed |
|---|---|---|
| Authentication | JWT HS256, 15 min, secret shared by gateway + auth (default `change-me-…` hardcoded in YAML and compose) | **RS256/ES256**: auth signs with a private key and publishes a JWKS; the gateway and services verify with the public key, so a compromised service can't mint tokens. Secrets from a vault or K8s secrets. |
| Filter wiring | Likely runs after authorization (#14) | `addFilterAt(…, AUTHENTICATION)` or `oauth2ResourceServer().jwt()` |
| Authorization | ❌ IDOR (#1) | Identity from the token only (`X-User-Id` set by the gateway); ownership checks in services; `hasRole('ADMIN')` for admin APIs |
| Internal endpoints | Exposed (#11) | `/internal/**` not routed; mTLS between services (a service mesh like Istio/Linkerd does it transparently) |
| Direct service ports | 8081–8087 published | Only the gateway is exposed; services on a private network |
| Refresh tokens | Stored hashed ✅; no refresh or rotation endpoint | Rotation (one-time use; reuse detection revokes the whole token family) |
| Transport | HTTP | TLS everywhere, HSTS |
| Input validation | Bean Validation on DTOs ✅ (with gaps: #12, #13) | Complete it; reject unknown JSON fields |
| Secrets in git | Only demo defaults (`trading/trading`, `change-me…`) | Never commit real ones; `.env` is already gitignored ✅ |
| Audit | Wallet ledger ✅ | An immutable audit log of security events (logins, failures, withdrawals) |
| CSRF | Disabled (fine for a bearer-token API with no cookies) | Keep disabled; set CORS explicitly |

---

## 13. Logging, monitoring and tracing (observability)

**The three pillars**
| Pillar | Today | Proposed |
|---|---|---|
| **Logs** | Plain text in each container; pattern includes `traceId`/`spanId` *if* config reaches the service (#15) | JSON logs → Loki or ELK/OpenSearch; always include `orderId`, `userId`, `symbol` |
| **Metrics** | Micrometer + `/actuator/prometheus`; Prometheus scrapes 8 targets; Grafana has 1 panel (HTTP rate) | Dashboards below + alerting rules |
| **Traces** | Brave/Zipkin in 5 of 8 services; endpoint not configured for containers (#15) | OpenTelemetry; propagate trace context **through Kafka headers** so one order is a single trace from HTTP to settlement |

**Metrics that matter for this system (PROPOSED):**
| Metric | Why |
|---|---|
| **Kafka consumer lag** per group | The #1 health signal in an event-driven system. Growing lag on `wallet-service-settlement` means balances are getting stale. |
| DLQ message count | Every DLQ message is a money inconsistency until handled |
| `place()` latency p50/p99, split into DB / wallet HTTP / Kafka | Find the slow step |
| Engine: orders/s, match latency p99, book depth per symbol | Capacity and anomaly detection |
| `hikaricp_connections_pending` | Early warning of pool exhaustion (Phase 6 §1.10) |
| Reconciliation-query mismatches (Phase 6, I1–I3) | **A business-correctness alert**, more important than CPU |
| Gateway 401/429/5xx rates | Security and abuse |

**Method:** RED (Rate, Errors, Duration) for services · USE (Utilization, Saturation, Errors) for resources · define **SLOs**, e.g. "99.9% of orders acknowledged in < 200 ms", "settlement lag < 5 s", and alert on SLO burn, not on every spike.

---

## 14. Distributed transactions, eventual consistency, idempotency

### 14.1 Why not two-phase commit (2PC/XA)?
2PC: a coordinator asks every participant "can you commit?", then "commit!". It's correct, but **blocking** (a participant waits with locks held if the coordinator dies), slow, and **Kafka can't take part in an XA transaction with MySQL**. Modern systems use:
- **Outbox** (local transaction + an asynchronous, reliable publish)
- **Saga** (a sequence of local transactions plus compensations)
- **Idempotent consumers** (so at-least-once delivery behaves like exactly-once)

### 14.2 Saga for order placement (PROPOSED)
| Step | Local transaction | Compensation if a later step fails |
|---|---|---|
| 1 | order-service: insert order `PENDING` + idempotency key | mark `REJECTED` |
| 2 | wallet-service: reserve(orderId) (idempotent) | release(orderId) (idempotent; endpoint exists) |
| 3 | order-service: `ACCEPTED` + outbox(order-created) | engine cancel command |
| 4 | engine: match | — (trades are final; no compensation, only offsetting trades) |

### 14.3 Eventual consistency in OrderFlow (IMPLEMENTED, whether or not it was intended)
| What a user does | What they may briefly see | Converges when |
|---|---|---|
| Place an order, then `GET /orders/open` | `NEW` while it has already been `FILLED` | order-service consumes the status event |
| Order fills, then check balance | Funds still `reserved`, BTC not yet credited | wallet consumes `trade-executed` |
| Trade happens, then `GET /market-data/ticker` | The old price | market-data consumes the trade |
| `DELETE /orders/{id}` returns 200 | Order still `NEW` | engine processes the cancel |

**How to make it acceptable:** document it in the API (`202 Accepted`), return a status the client can poll, push updates over WebSocket, include a version or sequence number so clients can tell what's newer, and **monitor the lag** (consumer lag = how stale things are).

### 14.4 Idempotency audit (every write path)
| Path | Idempotent today? | Mechanism / gap |
|---|---|---|
| `POST /orders` | Sequential ✅ / concurrent ❌ (#10) | `idempotency_keys` unique (user, key) |
| `DELETE /orders/{id}` | ✅ effectively | The engine ignores unknown orders |
| `POST /wallet/deposit`, `/withdraw` | ❌ | No key. A retried withdraw = a double withdraw. |
| `POST /wallet/reserve` | ⚠️ rejects duplicates with 400 | Should return the existing reservation |
| `release` | ✅ | Status check (`RESERVED` only) |
| Engine `OrderCommand` | ❌ | A redelivered command is added to the book **twice** |
| Wallet `applyTrade` | ❌ | Redelivery after a commit-but-before-offset-commit **settles twice**; `consumeReservation` underflow may catch some cases |
| Order `applyStatus` | ⚠️ | Idempotent in effect (it overwrites), but appends a duplicate `order_events` row |
| Trade `persist` | ✅ | `existsById(tradeId)` + PK |
| Market data | ✅ | Overwrites; recent trades may duplicate |

**Fix pattern (PROPOSED, one for all consumers):** a `processed_events(consumer, event_id)` primary key, inserted **in the same DB transaction** as the business change (Phase 4, Template Method example). The engine needs the deterministic IDs from §6.3 for this to work after replay.

---

## 15. "Design a stock exchange": the 45-minute HLD script using OrderFlow

1. **Requirements (5 min).** Place, cancel, match (price-time), balances, trade history, market data. NFRs: correctness (no money created or lost), p99 order acknowledgement < 50 ms, per-symbol ordering, auditability, 99.99% availability for order entry.
2. **Estimates (3 min).** §2.
3. **API (3 min).** `POST /orders` (Idempotency-Key header) → 201 / 202; `DELETE /orders/{id}` → 202; `GET /orders?cursor=`; WebSocket `/stream/market-data/{symbol}`.
4. **High-level diagram (7 min).** Gateway → Order/Risk (funds check) → **sequencer** (Kafka partition per symbol) → **matching engine** (in-memory, single-threaded per symbol) → event log → settlement (wallet), trade store, market-data fan-out, notifications.
5. **Deep dive 1: the matching engine (10 min).** TreeMap + FIFO + index (Phase 5), single writer, determinism, snapshot + replay, hot standby (§6).
6. **Deep dive 2: consistency of money (10 min).** Reserve before match, settle by events, idempotent per-leg settlement, outbox, reconciliation, ledger (Phase 6).
7. **Scaling and failure (5 min).** Shard by symbol (engine), by user (wallet/orders); replicas for history; Redis read models; what happens when the engine, Kafka or a DB dies.
8. **Wrap-up (2 min).** What I'd build first (correctness fixes), what I'd measure (consumer lag, reconciliation).

"OrderFlow implements steps 4–5 in a simplified form, and I've audited where it falls short in 6 and 7." That one sentence shows depth and honesty.

---

## Self-check
1. Why can't you scale the matching engine for BTC-USD by adding instances? What *can* you scale?
2. Two market-data-service instances behind a load balancer return different order books for ETH-USD. Explain exactly why, from the consumer group configuration.
3. After sharding wallets by user, `applyTrade` can't be one transaction. How do you keep money correct?
4. Name three places OrderFlow is eventually consistent, and how a client would notice each one.
5. What one curl command would confirm or rule out finding #14?
