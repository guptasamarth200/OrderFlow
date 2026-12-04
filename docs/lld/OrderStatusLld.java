import java.math.BigDecimal;
import java.util.*;

/**
 * LLD 6 - Order Status Tracking with the State pattern.
 *
 * OrderFlow today (OrderService.applyStatus): sets whatever status the event says. No transition
 * rules, no duplicate detection, no ordering guard. This design fixes all three (PROPOSED for OrderFlow).
 *
 * Run (Java 17+):  java docs/lld/OrderStatusLld.java
 */
public class OrderStatusLld {

    enum Status { NEW, PARTIALLY_FILLED, FILLED, CANCELLED, REJECTED }
    enum Kind { FILL, CANCEL, REJECT }
    enum ApplyResult { APPLIED, DUPLICATE, STALE, INVALID_TRANSITION }

    /** sequence = per-order counter assigned by the matching engine (OrderFlow's events do not carry one yet). */
    record StatusEvent(String eventId, long sequence, Kind kind, BigDecimal quantity) { }
    record StatusChange(Status from, Status to, String reason) { }

    interface StatusListener { void onChange(TrackedOrder order, StatusChange change); }

    // ---------------- State pattern ----------------
    interface OrderState {
        Status status();
        default OrderState onFill(TrackedOrder order, BigDecimal qty) { throw invalid("fill"); }
        default OrderState onCancel(TrackedOrder order) { throw invalid("cancel"); }
        default OrderState onReject(TrackedOrder order) { throw invalid("reject"); }
        private IllegalStateException invalid(String action) {
            return new IllegalStateException("cannot " + action + " when " + status());
        }
    }

    /** Shared behaviour for states that can still be filled or cancelled. */
    abstract static class ActiveState implements OrderState {
        public OrderState onFill(TrackedOrder order, BigDecimal qty) {
            BigDecimal newFilled = order.filled().add(qty);
            int cmp = newFilled.compareTo(order.quantity());
            if (qty.signum() <= 0 || cmp > 0) throw new IllegalStateException("overfill: " + newFilled + " > " + order.quantity());
            order.setFilled(newFilled);
            return cmp == 0 ? FILLED : PARTIALLY_FILLED;
        }
        public OrderState onCancel(TrackedOrder order) { return CANCELLED; }
    }

    static final OrderState NEW = new ActiveState() {
        public Status status() { return Status.NEW; }
        @Override public OrderState onReject(TrackedOrder order) { return REJECTED; } // only NEW can be rejected
    };
    static final OrderState PARTIALLY_FILLED = new ActiveState() {
        public Status status() { return Status.PARTIALLY_FILLED; }
    };
    static final OrderState FILLED = () -> Status.FILLED;        // terminal: every action throws
    static final OrderState CANCELLED = () -> Status.CANCELLED;  // terminal
    static final OrderState REJECTED = () -> Status.REJECTED;    // terminal

    // ---------------- Context ----------------
    static final class TrackedOrder {
        private final String id;
        private final BigDecimal quantity;
        private BigDecimal filled = BigDecimal.ZERO;
        private OrderState state = NEW;
        private long lastSequence = 0;
        private final Set<String> appliedEventIds = new HashSet<>();
        private final List<StatusChange> history = new ArrayList<>();
        private final List<StatusListener> listeners = new ArrayList<>();

        TrackedOrder(String id, BigDecimal quantity) { this.id = id; this.quantity = quantity; }

        void addListener(StatusListener l) { listeners.add(l); }

        /** Idempotent, order-aware event application - what applyStatus() should do. */
        ApplyResult apply(StatusEvent e) {
            if (appliedEventIds.contains(e.eventId())) return ApplyResult.DUPLICATE;   // Kafka redelivery
            if (e.sequence() <= lastSequence) return ApplyResult.STALE;                // out-of-order
            OrderState before = state;
            OrderState after;
            try {
                after = switch (e.kind()) {
                    case FILL -> state.onFill(this, e.quantity());
                    case CANCEL -> state.onCancel(this);
                    case REJECT -> state.onReject(this);
                };
            } catch (IllegalStateException invalid) {
                return ApplyResult.INVALID_TRANSITION;  // in production: log + alert, do not crash the consumer
            }
            state = after;
            lastSequence = e.sequence();
            appliedEventIds.add(e.eventId());
            StatusChange change = new StatusChange(before.status(), after.status(), e.kind().name());
            history.add(change);
            listeners.forEach(l -> l.onChange(this, change));
            return ApplyResult.APPLIED;
        }

        String id() { return id; }
        BigDecimal quantity() { return quantity; }
        BigDecimal filled() { return filled; }
        void setFilled(BigDecimal filled) { this.filled = filled; }
        Status status() { return state.status(); }
        List<StatusChange> history() { return List.copyOf(history); }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        TrackedOrder order = new TrackedOrder("o1", new BigDecimal("3"));
        List<StatusChange> notified = new ArrayList<>();
        order.addListener((o, c) -> notified.add(c));

        check(order.apply(new StatusEvent("e1", 1, Kind.FILL, BigDecimal.ONE)) == ApplyResult.APPLIED, "first fill");
        check(order.status() == Status.PARTIALLY_FILLED, "partially filled");
        check(order.apply(new StatusEvent("e1", 1, Kind.FILL, BigDecimal.ONE)) == ApplyResult.DUPLICATE, "redelivery ignored");
        check(order.filled().compareTo(BigDecimal.ONE) == 0, "duplicate did not double-count");
        check(order.apply(new StatusEvent("e0", 0, Kind.CANCEL, null)) == ApplyResult.STALE, "older event ignored");
        check(order.apply(new StatusEvent("e2", 2, Kind.FILL, new BigDecimal("5"))) == ApplyResult.INVALID_TRANSITION, "overfill refused");
        check(order.apply(new StatusEvent("e3", 3, Kind.FILL, new BigDecimal("2"))) == ApplyResult.APPLIED, "final fill");
        check(order.status() == Status.FILLED, "filled");
        check(order.apply(new StatusEvent("e4", 4, Kind.CANCEL, null)) == ApplyResult.INVALID_TRANSITION, "cannot cancel FILLED");
        check(notified.size() == 2 && order.history().size() == 2, "history + listeners");

        TrackedOrder fresh = new TrackedOrder("o2", BigDecimal.ONE);
        check(fresh.apply(new StatusEvent("r1", 1, Kind.REJECT, null)) == ApplyResult.APPLIED && fresh.status() == Status.REJECTED, "NEW -> REJECTED");

        System.out.println("OrderStatusLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
