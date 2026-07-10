package com.example.trading.order.dto;

import com.example.trading.common.dto.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderResponse(UUID id, UUID userId, String symbol, OrderSide side, OrderType type, BigDecimal quantity, BigDecimal price, BigDecimal filledQuantity, OrderStatus status, Instant createdAt) {
}
