package com.example.trading.common.event;

import com.example.trading.common.dto.OrderSide;
import com.example.trading.common.dto.OrderType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderCommand(
        UUID orderId,
        UUID userId,
        String symbol,
        OrderSide side,
        OrderType type,
        BigDecimal quantity,
        BigDecimal price,
        Instant createdAt
) {
}
