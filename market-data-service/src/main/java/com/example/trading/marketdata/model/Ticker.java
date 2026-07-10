package com.example.trading.marketdata.model;

import java.math.BigDecimal;
import java.time.Instant;

public record Ticker(String symbol, BigDecimal lastPrice, BigDecimal lastQuantity, Instant updatedAt) {
}
