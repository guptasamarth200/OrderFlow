package com.example.trading.marketdata.consumer;

import com.example.trading.common.event.*;
import com.example.trading.marketdata.service.MarketDataService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class MarketDataConsumer {
    private final MarketDataService service;

    public MarketDataConsumer(MarketDataService service) {
        this.service = service;
    }

    @KafkaListener(
            topics = TopicNames.MARKET_DATA_UPDATED,
            groupId = "market-data-service-depth",
            properties = "spring.json.value.default.type=com.example.trading.common.event.MarketDepthEvent"
    )
    public void depth(MarketDepthEvent event) {
        service.onDepth(event);
    }

    @KafkaListener(
            topics = TopicNames.TRADE_EXECUTED,
            groupId = "market-data-service-trades",
            properties = "spring.json.value.default.type=com.example.trading.common.event.TradeExecutedEvent"
    )
    public void trade(TradeExecutedEvent event) {
        service.onTrade(event);
    }
}
