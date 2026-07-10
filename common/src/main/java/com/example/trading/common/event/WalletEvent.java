package com.example.trading.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record WalletEvent(
        UUID eventId,
        UUID userId,
        String asset,
        BigDecimal availableDelta,
        BigDecimal reservedDelta,
        String reason,
        UUID referenceId,
        Instant occurredAt
) {
}
