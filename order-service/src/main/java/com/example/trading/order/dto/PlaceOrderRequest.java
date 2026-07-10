package com.example.trading.order.dto;

import com.example.trading.common.dto.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;

public record PlaceOrderRequest(
        @NotNull UUID userId,
        @NotBlank @Size(max = 24) String symbol,
        @NotNull OrderSide side,
        @NotNull OrderType type,
        @NotNull @Positive BigDecimal quantity,
        @Positive BigDecimal price,
        @NotBlank @Size(max = 120) String idempotencyKey
) {
}
