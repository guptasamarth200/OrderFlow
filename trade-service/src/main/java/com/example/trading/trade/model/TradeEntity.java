package com.example.trading.trade.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "trades", indexes = {
        @Index(name = "idx_trades_symbol_time", columnList = "symbol,executedAt"),
        @Index(name = "idx_trades_buyer", columnList = "buyerUserId"),
        @Index(name = "idx_trades_seller", columnList = "sellerUserId")
})
public class TradeEntity {
    @Id
    private UUID id;
    @Column(nullable = false, length = 24)
    private String symbol;
    @Column(nullable = false)
    private UUID buyOrderId;
    @Column(nullable = false)
    private UUID sellOrderId;
    @Column(nullable = false)
    private UUID buyerUserId;
    @Column(nullable = false)
    private UUID sellerUserId;
    @Column(nullable = false, precision = 38, scale = 18)
    private BigDecimal quantity;
    @Column(nullable = false, precision = 38, scale = 18)
    private BigDecimal price;
    @Column(nullable = false)
    private Instant executedAt;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getSymbol() { return symbol; }
    public void setSymbol(String symbol) { this.symbol = symbol; }
    public UUID getBuyOrderId() { return buyOrderId; }
    public void setBuyOrderId(UUID buyOrderId) { this.buyOrderId = buyOrderId; }
    public UUID getSellOrderId() { return sellOrderId; }
    public void setSellOrderId(UUID sellOrderId) { this.sellOrderId = sellOrderId; }
    public UUID getBuyerUserId() { return buyerUserId; }
    public void setBuyerUserId(UUID buyerUserId) { this.buyerUserId = buyerUserId; }
    public UUID getSellerUserId() { return sellerUserId; }
    public void setSellerUserId(UUID sellerUserId) { this.sellerUserId = sellerUserId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Instant getExecutedAt() { return executedAt; }
    public void setExecutedAt(Instant executedAt) { this.executedAt = executedAt; }
}
