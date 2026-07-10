package com.example.trading.matching.book;

import com.example.trading.common.dto.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public class BookOrder {
    private final UUID orderId;
    private final UUID userId;
    private final String symbol;
    private final OrderSide side;
    private final OrderType type;
    private final BigDecimal price;
    private final BigDecimal originalQuantity;
    private BigDecimal remainingQuantity;
    private final Instant createdAt;

    public BookOrder(UUID orderId, UUID userId, String symbol, OrderSide side, OrderType type, BigDecimal price, BigDecimal originalQuantity, Instant createdAt) {
        this.orderId = orderId;
        this.userId = userId;
        this.symbol = symbol;
        this.side = side;
        this.type = type;
        this.price = price;
        this.originalQuantity = originalQuantity;
        this.remainingQuantity = originalQuantity;
        this.createdAt = createdAt;
    }

    public UUID orderId() { return orderId; }
    public UUID userId() { return userId; }
    public String symbol() { return symbol; }
    public OrderSide side() { return side; }
    public OrderType type() { return type; }
    public BigDecimal price() { return price; }
    public BigDecimal originalQuantity() { return originalQuantity; }
    public BigDecimal remainingQuantity() { return remainingQuantity; }
    public Instant createdAt() { return createdAt; }
    public boolean filled() { return remainingQuantity.signum() == 0; }
    public void fill(BigDecimal quantity) { remainingQuantity = remainingQuantity.subtract(quantity); }
}
