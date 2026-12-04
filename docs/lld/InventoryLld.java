import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * LLD 3 - Inventory Management with reservations.
 *
 * Direct analogue of OrderFlow's wallet-service:
 *   StockItem.available / reserved   <->  Wallet.available / reserved
 *   Reservation (RESERVED/COMMITTED/RELEASED) <-> BalanceReservation (RESERVED/CONSUMED/RELEASED)
 *   per-SKU lock                      <->  SELECT ... FOR UPDATE in WalletRepository.lockByUserIdAndAsset
 *
 * Adds two things OrderFlow lacks (PROPOSED there): locks taken in a global sorted order (no deadlock,
 * see WalletService.applyTrade), and explicit reservation state checks on every transition.
 *
 * Run (Java 17+):  java docs/lld/InventoryLld.java
 */
public class InventoryLld {

    enum ReservationStatus { RESERVED, COMMITTED, RELEASED }

    static final class StockItem {
        final String sku;
        int available;
        int reserved;
        StockItem(String sku) { this.sku = sku; }
    }

    static final class Reservation {
        final String orderId;
        final Map<String, Integer> lines;
        ReservationStatus status = ReservationStatus.RESERVED;
        Reservation(String orderId, Map<String, Integer> lines) { this.orderId = orderId; this.lines = Map.copyOf(lines); }
    }

    static final class InventoryService {
        private final Map<String, StockItem> stock = new ConcurrentHashMap<>();
        private final Map<String, Reservation> reservations = new ConcurrentHashMap<>();
        private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

        void addStock(String sku, int qty) {
            withLocks(List.of(sku), () -> { stock.computeIfAbsent(sku, StockItem::new).available += qty; return null; });
        }

        /**
         * All-or-nothing across SKUs, idempotent per orderId.
         * @return true if the order holds a reservation after this call.
         */
        boolean reserve(String orderId, Map<String, Integer> lines) {
            if (lines.isEmpty() || lines.values().stream().anyMatch(q -> q <= 0)) throw new IllegalArgumentException("bad lines");
            return withLocks(lines.keySet(), () -> {
                Reservation existing = reservations.get(orderId);
                if (existing != null) return existing.status != ReservationStatus.RELEASED;   // retry of the same request
                for (var line : lines.entrySet()) {                                            // phase 1: check everything
                    StockItem item = stock.get(line.getKey());
                    if (item == null || item.available < line.getValue()) return false;
                }
                for (var line : lines.entrySet()) {                                            // phase 2: apply everything
                    StockItem item = stock.get(line.getKey());
                    item.available -= line.getValue();
                    item.reserved += line.getValue();
                }
                reservations.put(orderId, new Reservation(orderId, lines));
                return true;
            });
        }

        /** Order paid / shipped: reserved stock leaves the warehouse. */
        void commit(String orderId) { transition(orderId, ReservationStatus.COMMITTED); }

        /** Order cancelled / payment failed: reserved stock goes back to available. Safe to call twice. */
        void release(String orderId) { transition(orderId, ReservationStatus.RELEASED); }

        private void transition(String orderId, ReservationStatus target) {
            Reservation r = reservations.get(orderId);
            if (r == null) throw new NoSuchElementException("no reservation " + orderId);
            withLocks(r.lines.keySet(), () -> {
                if (r.status == target) return null;                                           // idempotent
                if (r.status != ReservationStatus.RESERVED) throw new IllegalStateException(r.status + " -> " + target);
                for (var line : r.lines.entrySet()) {
                    StockItem item = stock.get(line.getKey());
                    item.reserved -= line.getValue();
                    if (target == ReservationStatus.RELEASED) item.available += line.getValue();
                }
                r.status = target;
                return null;
            });
        }

        int available(String sku) { StockItem i = stock.get(sku); return i == null ? 0 : i.available; }
        int reserved(String sku) { StockItem i = stock.get(sku); return i == null ? 0 : i.reserved; }

        /** Locks are always acquired in sorted SKU order -> two orders for {A,B} and {B,A} cannot deadlock. */
        private <T> T withLocks(Collection<String> skus, Callable<T> body) {
            List<ReentrantLock> held = new ArrayList<>();
            for (String sku : new TreeSet<>(skus)) {
                ReentrantLock lock = locks.computeIfAbsent(sku, k -> new ReentrantLock());
                lock.lock();
                held.add(lock);
            }
            try {
                return body.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                for (int i = held.size() - 1; i >= 0; i--) held.get(i).unlock();
            }
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) throws Exception {
        InventoryService inventory = new InventoryService();

        // Scenario: 50 users race for the last unit.
        inventory.addStock("PHONE", 1);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String orderId = "order-" + i;
            futures.add(pool.submit(() -> {
                start.await();
                if (inventory.reserve(orderId, Map.of("PHONE", 1))) winners.incrementAndGet();
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) f.get();
        check(winners.get() == 1, "exactly one buyer gets the last unit, got " + winners.get());
        check(inventory.available("PHONE") == 0 && inventory.reserved("PHONE") == 1, "stock moved to reserved");

        // Idempotency + lifecycle.
        inventory.addStock("CASE", 5);
        check(inventory.reserve("o-1", Map.of("CASE", 2)), "reserve");
        check(inventory.reserve("o-1", Map.of("CASE", 2)), "retry returns true");
        check(inventory.available("CASE") == 3, "retry did not reserve twice");
        inventory.release("o-1");
        inventory.release("o-1");
        check(inventory.available("CASE") == 5 && inventory.reserved("CASE") == 0, "release is idempotent");
        try { inventory.commit("o-1"); check(false, "commit after release must fail"); }
        catch (IllegalStateException expected) { /* ok */ }

        // Multi-SKU all-or-nothing.
        check(!inventory.reserve("o-2", Map.of("CASE", 1, "PHONE", 1)), "PHONE unavailable -> nothing reserved");
        check(inventory.available("CASE") == 5, "CASE untouched after failed multi-SKU reserve");

        // Deadlock check: opposite SKU orders from two threads must finish.
        inventory.addStock("A", 100_000);
        inventory.addStock("B", 100_000);
        Future<?> t1 = pool.submit(() -> { for (int i = 0; i < 2000; i++) inventory.reserve("x" + i, new LinkedHashMap<>(Map.of("A", 1, "B", 1))); });
        Future<?> t2 = pool.submit(() -> { for (int i = 0; i < 2000; i++) inventory.reserve("y" + i, new LinkedHashMap<>(Map.of("B", 1, "A", 1))); });
        t1.get(10, TimeUnit.SECONDS);
        t2.get(10, TimeUnit.SECONDS);
        check(inventory.reserved("A") == 4000 && inventory.reserved("B") == 4000, "no deadlock, no lost updates");
        pool.shutdown();

        System.out.println("InventoryLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
