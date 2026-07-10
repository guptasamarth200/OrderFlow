package com.example.trading.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record MarketDepthEvent(
        String symbol,
        List<PriceLevel> bids,
        List<PriceLevel> asks,
        Instant updatedAt
) {
    public record PriceLevel(BigDecimal price, BigDecimal quantity) {
    }
}
