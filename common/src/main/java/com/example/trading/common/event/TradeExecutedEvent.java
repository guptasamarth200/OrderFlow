package com.example.trading.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TradeExecutedEvent(
        UUID tradeId,
        String symbol,
        UUID buyOrderId,
        UUID sellOrderId,
        UUID buyerUserId,
        UUID sellerUserId,
        BigDecimal quantity,
        BigDecimal price,
        Instant executedAt
) {
}
