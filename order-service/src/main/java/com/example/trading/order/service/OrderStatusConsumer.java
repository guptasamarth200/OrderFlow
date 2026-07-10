package com.example.trading.order.service;

import com.example.trading.common.event.OrderStatusEvent;
import com.example.trading.common.event.TopicNames;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class OrderStatusConsumer {
    private final OrderService orderService;

    public OrderStatusConsumer(OrderService orderService) {
        this.orderService = orderService;
    }

    @KafkaListener(
            topics = TopicNames.ORDER_STATUS_UPDATED,
            groupId = "order-service-status",
            properties = "spring.json.value.default.type=com.example.trading.common.event.OrderStatusEvent"
    )
    public void apply(OrderStatusEvent event) {
        orderService.applyStatus(event);
    }
}
