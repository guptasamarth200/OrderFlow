import java.math.BigDecimal;
import java.util.*;

/**
 * LLD 2 - Shopping Cart.  NOT IMPLEMENTED in OrderFlow (a trading system has no cart).
 * Generic e-commerce practice. The closest OrderFlow idea is "validate, then reserve, then accept".
 *
 * Key interview decisions shown here:
 *   - Cart stores the price seen when the item was added, but checkout RE-PRICES from the catalog.
 *   - Checkout produces an immutable OrderDraft snapshot (records), the cart itself is mutable.
 *   - Catalog and stock are interfaces (DIP) so checkout is unit-testable.
 *
 * Run (Java 17+):  java docs/lld/ShoppingCartLld.java
 */
public class ShoppingCartLld {

    record Product(String sku, String name, String category) { }

    interface PriceCatalog { BigDecimal currentPrice(String sku); }
    interface StockChecker { int available(String sku); }

    static final class CartItem {
        final Product product;
        private int quantity;
        final BigDecimal priceWhenAdded;
        CartItem(Product product, int quantity, BigDecimal priceWhenAdded) {
            this.product = product; this.quantity = quantity; this.priceWhenAdded = priceWhenAdded;
        }
        int quantity() { return quantity; }
    }

    static final class Cart {
        static final int MAX_PER_ITEM = 10;
        final String userId;
        private final Map<String, CartItem> items = new LinkedHashMap<>();   // keeps the order items were added

        Cart(String userId) { this.userId = userId; }

        void add(Product product, int quantity, BigDecimal price) {
            if (quantity <= 0) throw new IllegalArgumentException("quantity must be > 0");
            CartItem existing = items.get(product.sku());
            int newQty = (existing == null ? 0 : existing.quantity) + quantity;
            if (newQty > MAX_PER_ITEM) throw new IllegalArgumentException("max " + MAX_PER_ITEM + " per item");
            if (existing == null) items.put(product.sku(), new CartItem(product, quantity, price));
            else existing.quantity = newQty;
        }

        void updateQuantity(String sku, int quantity) {
            if (quantity < 0 || quantity > MAX_PER_ITEM) throw new IllegalArgumentException("bad quantity");
            if (quantity == 0) { items.remove(sku); return; }
            CartItem item = items.get(sku);
            if (item == null) throw new NoSuchElementException(sku);
            item.quantity = quantity;
        }

        Collection<CartItem> items() { return Collections.unmodifiableCollection(items.values()); }
        boolean isEmpty() { return items.isEmpty(); }
        void clear() { items.clear(); }
    }

    record OrderLine(String sku, int quantity, BigDecimal unitPrice) {
        BigDecimal total() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
    }

    record OrderDraft(String userId, List<OrderLine> lines, BigDecimal total, List<String> warnings) { }

    static final class CheckoutService {
        private final PriceCatalog catalog;
        private final StockChecker stock;
        CheckoutService(PriceCatalog catalog, StockChecker stock) { this.catalog = catalog; this.stock = stock; }

        OrderDraft checkout(Cart cart) {
            if (cart.isEmpty()) throw new IllegalStateException("cart is empty");
            List<OrderLine> lines = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            for (CartItem item : cart.items()) {
                String sku = item.product.sku();
                if (stock.available(sku) < item.quantity()) throw new IllegalStateException("out of stock: " + sku);
                BigDecimal now = catalog.currentPrice(sku);
                if (now.compareTo(item.priceWhenAdded) != 0) warnings.add(sku + " price changed " + item.priceWhenAdded + " -> " + now);
                lines.add(new OrderLine(sku, item.quantity(), now));
            }
            BigDecimal total = lines.stream().map(OrderLine::total).reduce(BigDecimal.ZERO, BigDecimal::add);
            return new OrderDraft(cart.userId, List.copyOf(lines), total, List.copyOf(warnings));
            // Next step (not shown): InventoryService.reserve(orderId, lines) -> PaymentService.pay(...) -> clear cart.
        }
    }

    // ---------------- Demo + checks ----------------
    public static void main(String[] args) {
        Product tee = new Product("TEE", "T-shirt", "apparel");
        Product mug = new Product("MUG", "Mug", "kitchen");
        Map<String, BigDecimal> prices = new HashMap<>(Map.of("TEE", new BigDecimal("300"), "MUG", new BigDecimal("150")));
        Map<String, Integer> stock = new HashMap<>(Map.of("TEE", 5, "MUG", 1));
        CheckoutService checkout = new CheckoutService(prices::get, sku -> stock.getOrDefault(sku, 0));

        Cart cart = new Cart("alice");
        cart.add(tee, 1, new BigDecimal("300"));
        cart.add(tee, 1, new BigDecimal("300"));
        cart.add(mug, 1, new BigDecimal("150"));
        check(cart.items().size() == 2, "same SKU merged into one line");

        prices.put("MUG", new BigDecimal("120"));
        OrderDraft draft = checkout.checkout(cart);
        check(draft.total().compareTo(new BigDecimal("720")) == 0, "re-priced total = 2*300 + 120");
        check(draft.warnings().size() == 1, "price change surfaced to the user");

        cart.updateQuantity("MUG", 0);
        check(cart.items().size() == 1, "quantity 0 removes the line");

        cart.updateQuantity("TEE", 6);
        try { checkout.checkout(cart); check(false, "must fail: only 5 TEE in stock"); }
        catch (IllegalStateException expected) { /* ok */ }

        try { cart.add(tee, 5, new BigDecimal("300")); check(false, "max per item"); }
        catch (IllegalArgumentException expected) { /* ok */ }

        System.out.println("ShoppingCartLld: all checks passed");
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
