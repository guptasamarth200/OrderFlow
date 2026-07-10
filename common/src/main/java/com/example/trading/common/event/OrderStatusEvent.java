package com.example.trading.common.event;

import com.example.trading.common.dto.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderStatusEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        String symbol,
        OrderStatus status,
        BigDecimal filledQuantity,
        BigDecimal remainingQuantity,
        String reason,
        Instant occurredAt
) {
}
