import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LLD 4 - Payment Processing.
 *
 * OrderFlow has NO payment gateway: POST /wallet/deposit just adds a number. The closest real
 * concept is trade settlement (WalletService.applyTrade). This design shows what a deposit-via-card
 * flow would look like.
 *
 * Patterns: Adapter (third-party SDKs), Strategy (route by payment method), State (payment lifecycle),
 *           idempotency key (same idea as OrderFlow's idempotency_keys table).
 *
 * Run (Java 17+):  java docs/lld/PaymentLld.java
 */
public class PaymentLld {

    enum PaymentStatus { CREATED, CAPTURED, FAILED, REFUNDED }

    record Money(BigDecimal amount, String currency) {
        Money {
            if (amount.signum() <= 0) throw new IllegalArgumentException("amount must be > 0");
            amount = amount.setScale(2, RoundingMode.UNNECESSARY); // fail fast on sub-cent amounts
        }
    }

    record GatewayResult(boolean success, String reference, boolean retryable, String error) {
        static GatewayResult ok(String ref) { return new GatewayResult(true, ref, false, null); }
        static GatewayResult fail(String error, boolean retryable) { return new GatewayResult(false, null, retryable, error); }
    }

    /** Our interface. Business code depends only on this (DIP). */
    interface PaymentGateway {
        GatewayResult charge(String idempotencyKey, Money amount, String token);
        GatewayResult refund(String reference, Money amount);
    }

    // ---------- A third-party SDK with an incompatible API (we cannot change it) ----------
    static final class FakeCardSdk {
        private final Map<String, String> chargesByKey = new HashMap<>();
        private int transientFailuresLeft;
        FakeCardSdk(int transientFailures) { this.transientFailuresLeft = transientFailures; }

        /** Amount in cents (long), returns a map, throws on errors. */
        Map<String, String> createCharge(long cents, String currency, String source, String idemKey) {
            if (transientFailuresLeft-- > 0) throw new RuntimeException("503 upstream timeout");
            if (source.startsWith("bad")) return Map.of("status", "declined");
            String id = chargesByKey.computeIfAbsent(idemKey, k -> "ch_" + chargesByKey.size()); // provider-side idempotency
            return Map.of("status", "succeeded", "id", id, "cents", Long.toString(cents));
        }
        Map<String, String> refund(String chargeId) { return Map.of("status", "succeeded", "id", "re_" + chargeId); }
    }

    /** Adapter: translates our interface to the SDK's shape (BigDecimal -> cents, exceptions -> results). */
    static final class CardGatewayAdapter implements PaymentGateway {
        private final FakeCardSdk sdk;
        CardGatewayAdapter(FakeCardSdk sdk) { this.sdk = sdk; }

        public GatewayResult charge(String key, Money money, String token) {
            try {
                long cents = money.amount().movePointRight(2).longValueExact();
                Map<String, String> r = sdk.createCharge(cents, money.currency(), token, key);
                return "succeeded".equals(r.get("status")) ? GatewayResult.ok(r.get("id")) : GatewayResult.fail(r.get("status"), false);
            } catch (RuntimeException e) {
                return GatewayResult.fail(e.getMessage(), true);   // network/5xx -> safe to retry with same key
            }
        }

        public GatewayResult refund(String reference, Money money) {
            Map<String, String> r = sdk.refund(reference);
            return GatewayResult.ok(r.get("id"));
        }
    }

    static final class Payment {
        final String id = UUID.randomUUID().toString();
        final String idempotencyKey, orderId, method;
        final Money amount;
        private PaymentStatus status = PaymentStatus.CREATED;
        private String gatewayReference;
        private String failureReason;
        private int attempts;

        Payment(String idempotencyKey, String orderId, Money amount, String method) {
            this.idempotencyKey = idempotencyKey; this.orderId = orderId; this.amount = amount; this.method = method;
        }

        void captured(String ref) { require(PaymentStatus.CREATED); status = PaymentStatus.CAPTURED; gatewayReference = ref; }
        void failed(String reason) { require(PaymentStatus.CREATED); status = PaymentStatus.FAILED; failureReason = reason; }
        void refunded() { require(PaymentStatus.CAPTURED); status = PaymentStatus.REFUNDED; }
        private void require(PaymentStatus expected) {
            if (status != expected) throw new IllegalStateException("payment is " + status + ", expected " + expected);
        }

        PaymentStatus status() { return status; }
        String gatewayReference() { return gatewayReference; }
        String failureReason() { return failureReason; }
        int attempts() { return attempts; }
    }

    static final class PaymentService {
        private final Map<String, PaymentGateway> gatewaysByMethod;      // Strategy: chosen at runtime
        private final Map<String, Payment> byIdempotencyKey = new ConcurrentHashMap<>();
        private final int maxAttempts;

        PaymentService(Map<String, PaymentGateway> gatewaysByMethod, int maxAttempts) {
            this.gatewaysByMethod = Map.copyOf(gatewaysByMethod);
            this.maxAttempts = maxAttempts;
        }

        Payment pay(String idempotencyKey, String orderId, Money amount, String method, String token) {
            PaymentGateway gateway = gatewaysByMethod.get(method);
            if (gateway == null) throw new IllegalArgumentException("unsupported method " + method);
            // computeIfAbsent is atomic per key: two identical concurrent requests get the same Payment.
            Payment payment = byIdempotencyKey.computeIfAbsent(idempotencyKey, k -> new Payment(k, orderId, amount, method));
            synchronized (payment) {
                if (!payment.orderId.equals(orderId) || !payment.amount.equals(amount))
                    throw new IllegalArgumentException("idempotency key reused with a different request");
                if (payment.status() != PaymentStatus.CREATED) return payment;            // replay -> original result
                GatewayResult result;
                do {
                    payment.attempts++;
                    result = gateway.charge(idempotencyKey, amount, token);              // same key every retry
                } while (!result.success() && result.retryable() && payment.attempts < maxAttempts);
                if (result.success()) payment.captured(result.reference());
                else payment.failed(result.error());
                return payment;
            }
        }

        Payment refund(String idempotencyKey) {
            Payment payment = byIdempotencyKey.get(idempotencyKey);
            if (payment == null) throw new NoSuchElementException(idempotencyKey);
            synchronized (payment) {
                payment.refunded();   // throws unless CAPTURED -> no double refunds
                gatewaysByMethod.get(payment.method).refund(payment.gatewayReference(), payment.amount);
                return payment;
            }
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        PaymentService service = new PaymentService(Map.of("CARD", new CardGatewayAdapter(new FakeCardSdk(2))), 3);
        Money hundred = new Money(new BigDecimal("100.00"), "USD");

        Payment p = service.pay("key-1", "order-1", hundred, "CARD", "tok_visa");
        check(p.status() == PaymentStatus.CAPTURED, "captured after transient failures");
        check(p.attempts() == 3, "retried twice then succeeded");

        Payment replay = service.pay("key-1", "order-1", hundred, "CARD", "tok_visa");
        check(replay == p, "same key returns the original payment, no second charge");

        try { service.pay("key-1", "order-1", new Money(new BigDecimal("5.00"), "USD"), "CARD", "tok"); check(false, "key reuse with different amount must fail"); }
        catch (IllegalArgumentException expected) { /* ok - OrderFlow's idempotency check does NOT do this comparison */ }

        Payment declined = service.pay("key-2", "order-2", hundred, "CARD", "bad_card");
        check(declined.status() == PaymentStatus.FAILED && declined.attempts() == 1, "declines are not retried");

        service.refund("key-1");
        check(p.status() == PaymentStatus.REFUNDED, "refunded");
        try { service.refund("key-1"); check(false, "double refund must fail"); }
        catch (IllegalStateException expected) { /* ok */ }

        try { new Money(new BigDecimal("1.005"), "USD"); check(false, "sub-cent amount must fail"); }
        catch (ArithmeticException expected) { /* ok */ }

        System.out.println("PaymentLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
