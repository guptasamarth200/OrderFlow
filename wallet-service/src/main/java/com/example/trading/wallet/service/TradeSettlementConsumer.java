package com.example.trading.wallet.service;

import com.example.trading.common.event.*;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class TradeSettlementConsumer {
    private final WalletService walletService;

    public TradeSettlementConsumer(WalletService walletService) {
        this.walletService = walletService;
    }

    @KafkaListener(
            topics = TopicNames.TRADE_EXECUTED,
            groupId = "wallet-service-settlement",
            properties = "spring.json.value.default.type=com.example.trading.common.event.TradeExecutedEvent"
    )
    public void settle(TradeExecutedEvent event) {
        walletService.applyTrade(event);
    }
}
