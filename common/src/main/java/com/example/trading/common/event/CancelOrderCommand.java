package com.example.trading.common.event;

import java.time.Instant;
import java.util.UUID;

public record CancelOrderCommand(
        UUID orderId,
        UUID userId,
        String symbol,
        Instant requestedAt
) {
}
