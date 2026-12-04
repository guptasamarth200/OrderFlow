import java.math.BigDecimal;
import java.util.*;

/**
 * LLD 1 - Order Management + Matching (grounded in OrderFlow's matching-engine-service).
 *
 * Improvements over the real OrderBook (each one is PROPOSED for OrderFlow, implemented here):
 *   - MatchPolicy strategy per order type (OCP: add IOC without editing OrderBook)   -> Strategy
 *   - Market BUY protection price actually enforced (fixes Phase 1 finding #6)
 *   - Price level = LinkedHashMap, so cancel is O(1) instead of a linear scan          -> DSA
 *   - Validation rules as a chain instead of one if/else method                       -> Chain of Responsibility
 *   - Trade listeners                                                                  -> Observer
 *
 * Run (Java 17+):  java docs/lld/OrderMatchingLld.java
 */
public class OrderMatchingLld {

    enum Side { BUY, SELL }
    enum OrderType { LIMIT, MARKET, IOC }
    enum Status { NEW, PARTIALLY_FILLED, FILLED, CANCELLED }

    static final class Order {
        private final String id, userId, symbol;
        private final Side side;
        private final OrderType type;
        private final BigDecimal price;      // LIMIT/IOC: limit price. MARKET: optional protection price.
        private final BigDecimal quantity;
        private BigDecimal remaining;
        private Status status = Status.NEW;

        Order(String id, String userId, String symbol, Side side, OrderType type, BigDecimal price, BigDecimal quantity) {
            this.id = id; this.userId = userId; this.symbol = symbol; this.side = side;
            this.type = type; this.price = price; this.quantity = quantity; this.remaining = quantity;
        }

        static Order limit(String id, String user, String symbol, Side side, String price, String qty) {
            return new Order(id, user, symbol, side, OrderType.LIMIT, new BigDecimal(price), new BigDecimal(qty));
        }

        /** Encapsulation: remaining quantity can only shrink through fill(), never be set directly. */
        void fill(BigDecimal qty) {
            if (qty.signum() <= 0 || qty.compareTo(remaining) > 0) throw new IllegalArgumentException("bad fill " + qty);
            remaining = remaining.subtract(qty);
            status = remaining.signum() == 0 ? Status.FILLED : Status.PARTIALLY_FILLED;
        }

        void cancel() {
            if (status == Status.FILLED || status == Status.CANCELLED) throw new IllegalStateException("cannot cancel " + status);
            status = Status.CANCELLED;
        }

        String id() { return id; }
        String userId() { return userId; }
        String symbol() { return symbol; }
        Side side() { return side; }
        OrderType type() { return type; }
        BigDecimal price() { return price; }
        BigDecimal quantity() { return quantity; }
        BigDecimal remaining() { return remaining; }
        Status status() { return status; }
    }

    record Trade(String buyOrderId, String sellOrderId, BigDecimal price, BigDecimal quantity) { }

    // ---------------- Strategy: how each order type matches ----------------
    interface MatchPolicy {
        boolean crosses(Order incoming, BigDecimal bestOppositePrice);
        boolean restsRemainder();
    }

    static final class LimitPolicy implements MatchPolicy {
        public boolean crosses(Order in, BigDecimal best) {
            return in.side() == Side.BUY ? in.price().compareTo(best) >= 0 : in.price().compareTo(best) <= 0;
        }
        public boolean restsRemainder() { return true; }
    }

    static final class MarketPolicy implements MatchPolicy {
        private final LimitPolicy priceCheck = new LimitPolicy();
        public boolean crosses(Order in, BigDecimal best) {
            return in.price() == null || priceCheck.crosses(in, best); // protection price enforced when present
        }
        public boolean restsRemainder() { return false; }
    }

    /** Immediate-Or-Cancel: matches like a limit order, but never rests. Added without touching OrderBook. */
    static final class IocPolicy implements MatchPolicy {
        private final LimitPolicy priceCheck = new LimitPolicy();
        public boolean crosses(Order in, BigDecimal best) { return priceCheck.crosses(in, best); }
        public boolean restsRemainder() { return false; }
    }

    // ---------------- Chain of Responsibility: validation ----------------
    interface OrderRule { void check(Order order); }

    static final class PositiveQuantityRule implements OrderRule {
        public void check(Order o) {
            if (o.quantity() == null || o.quantity().signum() <= 0) throw new IllegalArgumentException("quantity must be > 0");
        }
    }

    static final class PriceRequiredRule implements OrderRule {
        public void check(Order o) {
            if (o.type() != OrderType.MARKET && o.price() == null) throw new IllegalArgumentException(o.type() + " requires price");
        }
    }

    // ---------------- Observer ----------------
    interface TradeListener { void onTrade(Trade trade); }

    // ---------------- The book ----------------
    static final class OrderBook {
        // price -> FIFO of orders at that price. LinkedHashMap keeps insertion order AND gives O(1) remove by id.
        private final NavigableMap<BigDecimal, LinkedHashMap<String, Order>> bids = new TreeMap<>(Comparator.reverseOrder());
        private final NavigableMap<BigDecimal, LinkedHashMap<String, Order>> asks = new TreeMap<>();
        private final Map<String, Order> index = new HashMap<>();

        List<Trade> add(Order in, MatchPolicy policy) {
            NavigableMap<BigDecimal, LinkedHashMap<String, Order>> opposite = in.side() == Side.BUY ? asks : bids;
            List<Trade> trades = new ArrayList<>();
            while (in.remaining().signum() > 0 && !opposite.isEmpty()) {
                Map.Entry<BigDecimal, LinkedHashMap<String, Order>> best = opposite.firstEntry();   // O(log P)
                if (!policy.crosses(in, best.getKey())) break;
                Iterator<Order> fifo = best.getValue().values().iterator();
                Order resting = fifo.next();                                                         // oldest first
                BigDecimal qty = in.remaining().min(resting.remaining());
                in.fill(qty);
                resting.fill(qty);
                trades.add(in.side() == Side.BUY
                        ? new Trade(in.id(), resting.id(), best.getKey(), qty)       // maker's price
                        : new Trade(resting.id(), in.id(), best.getKey(), qty));
                if (resting.remaining().signum() == 0) { fifo.remove(); index.remove(resting.id()); }
                if (best.getValue().isEmpty()) opposite.remove(best.getKey());
            }
            if (in.remaining().signum() > 0) {
                if (policy.restsRemainder()) {
                    (in.side() == Side.BUY ? bids : asks).computeIfAbsent(in.price(), p -> new LinkedHashMap<>()).put(in.id(), in);
                    index.put(in.id(), in);
                } else {
                    in.cancel();
                }
            }
            return trades;
        }

        /** O(1) average for the level removal + O(log P) to find the level. The real OrderBook scans the queue: O(k). */
        boolean cancel(String orderId) {
            Order o = index.remove(orderId);
            if (o == null) return false;
            NavigableMap<BigDecimal, LinkedHashMap<String, Order>> side = o.side() == Side.BUY ? bids : asks;
            LinkedHashMap<String, Order> level = side.get(o.price());
            level.remove(orderId);
            if (level.isEmpty()) side.remove(o.price());
            o.cancel();
            return true;
        }
    }

    // ---------------- Facade over books + policies + rules + listeners ----------------
    static final class MatchingEngine {
        private final Map<String, OrderBook> books = new HashMap<>();
        private final Map<OrderType, MatchPolicy> policies = new EnumMap<>(OrderType.class);
        private final List<OrderRule> rules;
        private final List<TradeListener> listeners = new ArrayList<>();

        MatchingEngine(List<OrderRule> rules) {
            this.rules = List.copyOf(rules);
            policies.put(OrderType.LIMIT, new LimitPolicy());
            policies.put(OrderType.MARKET, new MarketPolicy());
            policies.put(OrderType.IOC, new IocPolicy());
        }

        void addListener(TradeListener listener) { listeners.add(listener); }

        synchronized List<Trade> submit(Order order) {
            rules.forEach(rule -> rule.check(order));
            List<Trade> trades = books.computeIfAbsent(order.symbol(), s -> new OrderBook()).add(order, policies.get(order.type()));
            trades.forEach(t -> listeners.forEach(l -> l.onTrade(t)));
            return trades;
        }

        synchronized boolean cancel(String symbol, String orderId) {
            OrderBook book = books.get(symbol);
            return book != null && book.cancel(orderId);
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        MatchingEngine engine = new MatchingEngine(List.of(new PositiveQuantityRule(), new PriceRequiredRule()));
        List<Trade> notified = new ArrayList<>();
        engine.addListener(notified::add);

        Order s1 = Order.limit("s1", "alice", "BTC-USD", Side.SELL, "100", "1");
        Order s2 = Order.limit("s2", "bob", "BTC-USD", Side.SELL, "100", "2");
        engine.submit(s1);
        engine.submit(s2);
        Order b1 = Order.limit("b1", "carol", "BTC-USD", Side.BUY, "101", "2.5");
        List<Trade> trades = engine.submit(b1);

        check(trades.size() == 2, "two fills");
        check(trades.get(0).sellOrderId().equals("s1"), "time priority: s1 filled first");
        check(trades.get(0).price().compareTo(new BigDecimal("100")) == 0, "trade at maker price");
        check(s2.remaining().compareTo(new BigDecimal("0.5")) == 0, "s2 partially filled");
        check(b1.status() == Status.FILLED, "b1 filled");
        check(engine.cancel("BTC-USD", "s2") && s2.status() == Status.CANCELLED, "cancel resting order");
        check(!engine.cancel("BTC-USD", "s2"), "second cancel is a no-op");

        engine.submit(Order.limit("s3", "alice", "BTC-USD", Side.SELL, "120", "1"));
        Order marketBuy = new Order("m1", "dave", "BTC-USD", Side.BUY, OrderType.MARKET, new BigDecimal("110"), BigDecimal.ONE);
        check(engine.submit(marketBuy).isEmpty() && marketBuy.status() == Status.CANCELLED, "market protection price enforced");

        Order ioc = new Order("i1", "erin", "BTC-USD", Side.BUY, OrderType.IOC, new BigDecimal("99"), BigDecimal.ONE);
        engine.submit(ioc);
        check(ioc.status() == Status.CANCELLED, "IOC remainder cancelled, never rests");
        check(notified.size() == 2, "listener notified of every trade");

        try {
            engine.submit(new Order("x", "u", "BTC-USD", Side.BUY, OrderType.LIMIT, null, BigDecimal.ONE));
            check(false, "limit without price must be rejected");
        } catch (IllegalArgumentException expected) { /* ok */ }

        System.out.println("OrderMatchingLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
