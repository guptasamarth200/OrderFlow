import java.util.*;
import java.util.function.Consumer;

/**
 * LLD 5 - Notification System.
 *
 * OrderFlow today: notification-service just logs (NotificationService.orderStatus / trade).
 * Kafka topics already give us Observer at the system level; this is the in-service design.
 *
 * Patterns: Observer (EventBus), Strategy (one sender per channel), Decorator (RetryingSender wraps any sender),
 *           Idempotent consumer (eventId dedupe - Kafka delivers at least once).
 *
 * Run (Java 17+):  java docs/lld/NotificationLld.java
 */
public class NotificationLld {

    enum Channel { EMAIL, SMS, PUSH }

    record Notification(String eventId, String userId, Channel channel, String message) { }

    // Events (in OrderFlow these would be OrderStatusEvent / TradeExecutedEvent from Kafka)
    record OrderFilled(String eventId, String userId, String orderId) { }
    record OrderCancelled(String eventId, String userId, String orderId, String reason) { }

    static class SendException extends Exception {
        SendException(String message) { super(message); }
    }

    // ---------------- Strategy: one implementation per channel ----------------
    interface NotificationSender {
        Channel channel();
        void send(Notification n) throws SendException;
    }

    static final class RecordingSender implements NotificationSender {
        private final Channel channel;
        private int failuresLeft;
        final List<Notification> delivered = new ArrayList<>();
        RecordingSender(Channel channel, int failures) { this.channel = channel; this.failuresLeft = failures; }
        public Channel channel() { return channel; }
        public void send(Notification n) throws SendException {
            if (failuresLeft-- > 0) throw new SendException(channel + " provider down");
            delivered.add(n);
        }
    }

    // ---------------- Decorator: adds retries to ANY sender without changing it ----------------
    static final class RetryingSender implements NotificationSender {
        private final NotificationSender delegate;
        private final int maxAttempts;
        RetryingSender(NotificationSender delegate, int maxAttempts) { this.delegate = delegate; this.maxAttempts = maxAttempts; }
        public Channel channel() { return delegate.channel(); }
        public void send(Notification n) throws SendException {
            SendException last = null;
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                try { delegate.send(n); return; }
                catch (SendException e) { last = e; /* production: exponential backoff + jitter */ }
            }
            throw last;
        }
    }

    // ---------------- Observer: in-process event bus ----------------
    static final class EventBus {
        private final Map<Class<?>, List<Consumer<Object>>> subscribers = new HashMap<>();
        <E> void subscribe(Class<E> type, Consumer<E> listener) {
            subscribers.computeIfAbsent(type, t -> new ArrayList<>()).add(event -> listener.accept(type.cast(event)));
        }
        void publish(Object event) {
            subscribers.getOrDefault(event.getClass(), List.of()).forEach(l -> l.accept(event));
        }
    }

    static final class NotificationService {
        private final Map<Channel, NotificationSender> senders = new EnumMap<>(Channel.class);
        private final Map<String, Set<Channel>> preferences;
        private final Set<String> processedEventIds = new HashSet<>();   // production: DB table with unique key
        final List<Notification> deadLetters = new ArrayList<>();

        NotificationService(List<NotificationSender> senders, Map<String, Set<Channel>> preferences, EventBus bus) {
            senders.forEach(s -> this.senders.put(s.channel(), s));
            this.preferences = preferences;
            bus.subscribe(OrderFilled.class, e -> notify(e.eventId(), e.userId(), "Order " + e.orderId() + " filled"));
            bus.subscribe(OrderCancelled.class, e -> notify(e.eventId(), e.userId(), "Order " + e.orderId() + " cancelled: " + e.reason()));
        }

        private void notify(String eventId, String userId, String message) {
            if (!processedEventIds.add(eventId)) return;                   // duplicate delivery
            for (Channel channel : preferences.getOrDefault(userId, Set.of(Channel.EMAIL))) {
                Notification n = new Notification(eventId, userId, channel, message);
                try {
                    senders.get(channel).send(n);
                } catch (SendException e) {
                    deadLetters.add(n);                                     // one channel failing must not block others
                }
            }
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        RecordingSender email = new RecordingSender(Channel.EMAIL, 0);
        RecordingSender sms = new RecordingSender(Channel.SMS, 2);        // flaky: fails twice
        RecordingSender push = new RecordingSender(Channel.PUSH, 99);     // down
        EventBus bus = new EventBus();
        NotificationService service = new NotificationService(
                List.of(email, new RetryingSender(sms, 3), new RetryingSender(push, 3)),
                Map.of("alice", EnumSet.of(Channel.EMAIL, Channel.SMS), "bob", EnumSet.of(Channel.PUSH, Channel.EMAIL)),
                bus);

        bus.publish(new OrderFilled("evt-1", "alice", "o-1"));
        bus.publish(new OrderFilled("evt-1", "alice", "o-1"));            // Kafka redelivery
        check(email.delivered.size() == 1, "duplicate event delivered once");
        check(sms.delivered.size() == 1, "decorator retried flaky SMS until it worked");

        bus.publish(new OrderCancelled("evt-2", "bob", "o-2", "self-trade prevention"));
        check(email.delivered.size() == 2, "bob's email still sent while push is down");
        check(service.deadLetters.size() == 1 && service.deadLetters.get(0).channel() == Channel.PUSH, "push dead-lettered");

        bus.publish(new OrderFilled("evt-3", "carol", "o-3"));            // no preferences -> default EMAIL
        check(email.delivered.size() == 3, "default channel used");

        System.out.println("NotificationLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
