package com.example.trading.trade.consumer;

import com.example.trading.common.event.*;
import com.example.trading.trade.service.TradeService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class TradeConsumer {
    private final TradeService tradeService;

    public TradeConsumer(TradeService tradeService) {
        this.tradeService = tradeService;
    }

    @KafkaListener(topics = TopicNames.TRADE_EXECUTED, groupId = "trade-service")
    public void consume(TradeExecutedEvent event) {
        tradeService.persist(event);
    }
}
