package com.example.trading.wallet.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.UUID;

public record BalanceRequest(UUID userId, @NotBlank String asset, @Positive BigDecimal amount) {
}
