# OrderFlow: Findings and Improvements

All findings come from reading the code at commit `3799ee0`. None has been fixed yet. "Confidence" says how sure the finding is without running the system.

Effort: **S** < half a day · **M** 1–3 days · **L** a week or more. Each fix needs JDK 21 (+ Docker for integration tests).

## 1. All findings

| # | Finding | Where | Severity | Confidence | Fix | Effort |
|---|---|---|---|---|---|---|
| 1 | IDOR: `userId` comes from the body/query, not the JWT; services don't authorize | all controllers | High | Certain | Gateway sets `X-User-Id` from the JWT; services ignore client userId | M |
| 2 | Dual write: Kafka send inside the DB transaction before commit; the send result is ignored; the remote reservation can't roll back | `OrderService.place` | High | Certain | Outbox + idempotent reserve ([DATABASE_DESIGN Fix A](DATABASE_DESIGN.md)) | L |
| 3 | Settlement vs. release race across topics and consumer groups; `consumeReservation` ignores status | `WalletService` | High | High (reasoned) | One match event per batch, or deferred release; check `RESERVED` ([Fix B](DATABASE_DESIGN.md)) | M |
| 4 | A cancel can overtake its create (separate topics) | engine consumers | Medium | High | One `order-commands` topic ([Fix C](DATABASE_DESIGN.md)) | M |
| 5 | No engine recovery; the README's replay claim isn't implemented; random IDs and clock break replay | `MatchingEngineService`, `OrderBook` | High | Certain | Deterministic IDs, snapshots + replay ([SYSTEM_DESIGN §6.3](SYSTEM_DESIGN.md)) | L |
| 6 | MARKET BUY price guard not enforced → reservation underflow → DLQ | `OrderBook.crosses` | Medium | Certain | Enforce the protection price ([OrderMatchingLld](lld/OrderMatchingLld.java)) | S |
| 7 | Idempotency check-then-insert race (superseded by #10) | `OrderService.place` | — | — | see #10 | — |
| 8 | DLQ only in wallet; notification JSON type not configured | consumers | Low | Medium | Shared error handler; default type property | S |
| 9 | Minor: redundant ternary; cancel ignores status; engine/notification not scrapeable | various | Low | Certain | Small edits | S |
| 10 | Concurrent duplicate order → phantom order on the book (deferred INSERT) | `OrderService.place` | **Critical** | High (reasoned) | Claim the idempotency key first with an immediate insert | M |
| 11 | `/wallet/reserve` and `/wallet/release` routable through the gateway | gateway routes | High | Certain | `/internal/**`, unrouted; service auth | S |
| 12 | Lowercase symbol rejected (validated before uppercasing) | `OrderService.validate` | Low | Certain | Uppercase first | S |
| 13 | Missing `@NotNull` → NPE/constraint 500s | wallet DTOs, `PlaceOrderRequest.price` | Low | Certain | Add constraints | S |
| 14 | JWT `WebFilter` unordered → probably runs after authorization → 401 with valid tokens | `GatewaySecurityConfig` | High | **Likely: verify** | `addFilterAt(..., AUTHENTICATION)` | S |
| 15 | Config Server / Zipkin not wired for most containers | `docker-compose.yml`, `config-repo` | Low | High | Set `CONFIG_SERVER_URL`, `ZIPKIN_ENDPOINT` | S |
| 16 | Order → wallet bypasses discovery (fixed URL) | `OrderService` | Low | Certain | `@LoadBalanced` WebClient.Builder + `lb://wallet-service` | S |

## 2. Other improvements found during the database and system-design review

| Item | Fix | Effort |
|---|---|---|
| `WebClientResponseException` → 500; `NoSuchElementException` → 400 | Map to 409/404 | S |
| No WebClient timeout; HTTP call inside a transaction | `.timeout(2s)`; restructure `place` | S / M |
| `applyTrade` lock-order deadlock | Lock wallets sorted by (userId, asset) | S |
| `lockOrCreate` gap-lock deadlock on a first deposit | `INSERT … ON DUPLICATE KEY` then lock | S |
| Redundant indexes (`idx_wallets_user`, `idx_reservation_order`); unused `idx_orders_symbol_status`; missing `(user_id, created_at)` | Flyway `V2__indexes.sql` (never edit V1) | S |
| Extra merge SELECTs, no JDBC batching | `Persistable<UUID>`; `hibernate.jdbc.batch_size` | S |
| No pagination | Keyset pagination for history endpoints | M |
| `OrderEntity` has no `@Version`; `applyStatus` has no dedupe or sequence | Conditional update with `last_sequence` ([OrderStatusLld](lld/OrderStatusLld.java)) | M |
| Market-data can't run as several instances (shared consumer group) | Redis read model | M |
| `TIMESTAMP` 2038 limit | `DATETIME(6)` | S |
| Deposit/withdraw not idempotent | Idempotency key | M |
| Tests: only `OrderBookTest` | Service tests with Mockito; Testcontainers for MySQL + Kafka; a concurrency test for #10 | M–L |

## 3. Suggested order of contributions

**First week: small, low-risk, easy to demonstrate**
1. Verify #14 with one curl. If confirmed, fix it with a test. (A high-impact one-liner.)
2. Error mapping: insufficient funds → 409, not found → 404.
3. #12 and #13 validation fixes + unit tests.
4. #6 market protection price + extend `OrderBookTest`.
5. WebClient timeout.

**Then: correctness**
6. #10 claim-the-key-first, with a concurrent integration test that fails before the fix.
7. #3 one match event per batch (or deferred release) + a reconciliation query check in the test.
8. #11 + #1 authorization.

**Then: reliability**
9. #2 outbox. 10. #4 single command topic. 11. #5 deterministic IDs + snapshots.

**How to present each one (hiring-manager round):** "Found by reading X; reproduced with test Y, which failed; fixed by Z; the test now passes; here's the trade-off." **Only claim fixes you actually committed.** The git history after the `upstream-baseline` tag is your proof.
