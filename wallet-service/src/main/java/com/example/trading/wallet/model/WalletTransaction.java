package com.example.trading.wallet.model;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "wallet_transactions", indexes = @Index(name = "idx_wallet_tx_user", columnList = "userId,createdAt"))
public class WalletTransaction {
    @Id
    private UUID id = UUID.randomUUID();
    @Column(nullable = false)
    private UUID userId;
    @Column(nullable = false, length = 16)
    private String asset;
    @Column(nullable = false, precision = 38, scale = 18)
    private BigDecimal availableDelta;
    @Column(nullable = false, precision = 38, scale = 18)
    private BigDecimal reservedDelta;
    @Column(nullable = false, length = 80)
    private String reason;
    private UUID referenceId;
    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public String getAsset() { return asset; }
    public void setAsset(String asset) { this.asset = asset; }
    public BigDecimal getAvailableDelta() { return availableDelta; }
    public void setAvailableDelta(BigDecimal availableDelta) { this.availableDelta = availableDelta; }
    public BigDecimal getReservedDelta() { return reservedDelta; }
    public void setReservedDelta(BigDecimal reservedDelta) { this.reservedDelta = reservedDelta; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public UUID getReferenceId() { return referenceId; }
    public void setReferenceId(UUID referenceId) { this.referenceId = referenceId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
