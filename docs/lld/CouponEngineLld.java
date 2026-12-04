import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * LLD 7 - Coupon and Discount Engine.  NOT IMPLEMENTED in OrderFlow (no coupons in a trading engine;
 * the nearest real-world analogue would be maker/taker fee discounts).
 *
 * Patterns: Specification (composable eligibility rules), Strategy (discount calculation),
 *           Builder (Coupon has many optional fields).
 *
 * Run (Java 17+):  java docs/lld/CouponEngineLld.java
 */
public class CouponEngineLld {

    record CartLine(String sku, String category, BigDecimal unitPrice, int quantity) {
        BigDecimal total() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
    }

    record CartContext(String userId, List<CartLine> lines, boolean firstOrder, LocalDate today) {
        BigDecimal subtotal() { return lines.stream().map(CartLine::total).reduce(BigDecimal.ZERO, BigDecimal::add); }
    }

    // ---------------- Specification: small rules that combine ----------------
    interface EligibilityRule {
        boolean isSatisfiedBy(CartContext cart);
        default EligibilityRule and(EligibilityRule other) { return c -> isSatisfiedBy(c) && other.isSatisfiedBy(c); }
    }

    static EligibilityRule minSubtotal(String amount) { return c -> c.subtotal().compareTo(new BigDecimal(amount)) >= 0; }
    static EligibilityRule firstOrderOnly() { return CartContext::firstOrder; }
    static EligibilityRule validBetween(LocalDate from, LocalDate to) { return c -> !c.today().isBefore(from) && !c.today().isAfter(to); }
    static EligibilityRule hasCategory(String category) { return c -> c.lines().stream().anyMatch(l -> l.category().equals(category)); }

    // ---------------- Strategy: how much discount ----------------
    interface DiscountStrategy { BigDecimal discount(CartContext cart); }

    record PercentageOff(BigDecimal percent, BigDecimal cap) implements DiscountStrategy {
        public BigDecimal discount(CartContext c) {
            BigDecimal raw = c.subtotal().multiply(percent).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            return cap == null ? raw : raw.min(cap);
        }
    }

    record FlatOff(BigDecimal amount) implements DiscountStrategy {
        public BigDecimal discount(CartContext c) { return amount; }
    }

    /** Buy X get Y free on one SKU: every (x+y) units, y are free. */
    record BuyXGetYFree(String sku, int x, int y) implements DiscountStrategy {
        public BigDecimal discount(CartContext c) {
            return c.lines().stream().filter(l -> l.sku().equals(sku))
                    .map(l -> l.unitPrice().multiply(BigDecimal.valueOf((long) (l.quantity() / (x + y)) * y)))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    // ---------------- Builder ----------------
    static final class Coupon {
        final String code;
        final EligibilityRule rule;
        final DiscountStrategy strategy;
        final int perUserLimit;
        private int globalRemaining;

        private Coupon(Builder b) {
            code = b.code; rule = b.rule; strategy = b.strategy; perUserLimit = b.perUserLimit; globalRemaining = b.globalLimit;
        }

        static Builder builder(String code, DiscountStrategy strategy) { return new Builder(code, strategy); }

        static final class Builder {
            private final String code;
            private final DiscountStrategy strategy;
            private EligibilityRule rule = c -> true;
            private int perUserLimit = 1;
            private int globalLimit = Integer.MAX_VALUE;
            private Builder(String code, DiscountStrategy strategy) { this.code = code; this.strategy = strategy; }
            Builder when(EligibilityRule r) { rule = rule.and(r); return this; }
            Builder perUserLimit(int n) { perUserLimit = n; return this; }
            Builder globalLimit(int n) { globalLimit = n; return this; }
            Coupon build() { return new Coupon(this); }
        }
    }

    record Applied(String code, BigDecimal discount, BigDecimal payable) { }

    static final class CouponEngine {
        private final Map<String, Coupon> coupons = new LinkedHashMap<>();
        private final Map<String, Map<String, Integer>> usage = new HashMap<>();   // code -> user -> times used

        void register(Coupon c) { coupons.put(c.code, c); }

        /** Evaluates every coupon the user may still use and returns the biggest saving. */
        synchronized Optional<Applied> best(CartContext cart) {
            return coupons.values().stream()
                    .filter(c -> usable(c, cart))
                    .map(c -> apply(c, cart))
                    .max(Comparator.comparing(Applied::discount));
        }

        /** Check-and-consume must be atomic, otherwise two checkouts can both use a 1-use coupon. */
        synchronized Applied redeem(String code, CartContext cart) {
            Coupon c = coupons.get(code);
            if (c == null) throw new NoSuchElementException(code);
            if (!usable(c, cart)) throw new IllegalStateException("coupon not applicable: " + code);
            usage.computeIfAbsent(code, k -> new HashMap<>()).merge(cart.userId(), 1, Integer::sum);
            c.globalRemaining--;
            return apply(c, cart);
        }

        private boolean usable(Coupon c, CartContext cart) {
            int used = usage.getOrDefault(c.code, Map.of()).getOrDefault(cart.userId(), 0);
            return c.globalRemaining > 0 && used < c.perUserLimit && c.rule.isSatisfiedBy(cart);
        }

        private Applied apply(Coupon c, CartContext cart) {
            BigDecimal subtotal = cart.subtotal();
            BigDecimal discount = c.strategy.discount(cart).max(BigDecimal.ZERO).min(subtotal);   // never negative payable
            return new Applied(c.code, discount, subtotal.subtract(discount));
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        LocalDate today = LocalDate.of(2026, 12, 4);
        CartContext cart = new CartContext("alice", List.of(
                new CartLine("TEE", "apparel", new BigDecimal("300"), 2),
                new CartLine("SHOES", "footwear", new BigDecimal("900"), 1)), false, today);   // subtotal 1500

        CouponEngine engine = new CouponEngine();
        engine.register(Coupon.builder("SAVE10", new PercentageOff(BigDecimal.TEN, new BigDecimal("100"))).when(minSubtotal("1000")).build());
        engine.register(Coupon.builder("FLAT200", new FlatOff(new BigDecimal("200"))).when(minSubtotal("1200")).build());
        engine.register(Coupon.builder("WELCOME50", new PercentageOff(new BigDecimal("50"), new BigDecimal("300"))).when(firstOrderOnly()).build());
        engine.register(Coupon.builder("TEEB1G1", new BuyXGetYFree("TEE", 1, 1)).when(hasCategory("apparel"))
                .when(validBetween(today.minusDays(1), today.plusDays(1))).globalLimit(1).build());
        engine.register(Coupon.builder("HUGE", new FlatOff(new BigDecimal("5000"))).when(minSubtotal("99999")).build());

        Applied best = engine.best(cart).orElseThrow();
        check(best.code().equals("TEEB1G1") && best.discount().compareTo(new BigDecimal("300")) == 0, "BOGO wins: 300 > 200 > 100");
        check(best.payable().compareTo(new BigDecimal("1200")) == 0, "payable 1200");

        engine.redeem("TEEB1G1", cart);
        Applied next = engine.best(cart).orElseThrow();
        check(next.code().equals("FLAT200"), "global limit 1 exhausted -> next best is FLAT200");

        engine.redeem("FLAT200", cart);
        try { engine.redeem("FLAT200", cart); check(false, "per-user limit"); }
        catch (IllegalStateException expected) { /* ok */ }

        CartContext tiny = new CartContext("bob", List.of(new CartLine("MUG", "kitchen", new BigDecimal("150"), 1)), true, today);
        Applied welcome = engine.best(tiny).orElseThrow();
        check(welcome.code().equals("WELCOME50") && welcome.discount().compareTo(new BigDecimal("75.00")) == 0, "first-order 50%");

        Coupon greedy = Coupon.builder("X", new FlatOff(new BigDecimal("999"))).build();
        engine.register(greedy);
        check(engine.best(tiny).orElseThrow().payable().signum() == 0, "discount capped at subtotal");

        System.out.println("CouponEngineLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
