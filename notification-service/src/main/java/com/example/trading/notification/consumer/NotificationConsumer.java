package com.example.trading.notification.consumer;

import com.example.trading.common.event.*;
import com.example.trading.notification.service.NotificationService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class NotificationConsumer {
    private final NotificationService notificationService;

    public NotificationConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = TopicNames.ORDER_STATUS_UPDATED, groupId = "notification-service-orders")
    public void status(OrderStatusEvent event) {
        notificationService.orderStatus(event);
    }

    @KafkaListener(topics = TopicNames.TRADE_EXECUTED, groupId = "notification-service-trades")
    public void trade(TradeExecutedEvent event) {
        notificationService.trade(event);
    }
}
