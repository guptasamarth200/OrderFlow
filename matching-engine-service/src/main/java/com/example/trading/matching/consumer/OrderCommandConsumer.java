package com.example.trading.matching.consumer;

import com.example.trading.common.event.*;
import com.example.trading.matching.service.MatchingEngineService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class OrderCommandConsumer {
    private final MatchingEngineService matchingEngineService;

    public OrderCommandConsumer(MatchingEngineService matchingEngineService) {
        this.matchingEngineService = matchingEngineService;
    }

    @KafkaListener(
            topics = TopicNames.ORDER_CREATED,
            groupId = "matching-engine-service",
            properties = "spring.json.value.default.type=com.example.trading.common.event.OrderCommand"
    )
    public void orderCreated(OrderCommand command) {
        matchingEngineService.accept(command);
    }

    @KafkaListener(
            topics = TopicNames.ORDER_CANCELLED,
            groupId = "matching-engine-service",
            properties = "spring.json.value.default.type=com.example.trading.common.event.CancelOrderCommand"
    )
    public void orderCancelled(CancelOrderCommand command) {
        matchingEngineService.cancel(command);
    }
}
