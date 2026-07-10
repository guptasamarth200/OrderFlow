package com.example.trading.wallet.service;

import com.example.trading.common.event.OrderStatusEvent;
import com.example.trading.common.event.TopicNames;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class OrderStatusReservationConsumer {
    private final WalletService walletService;

    public OrderStatusReservationConsumer(WalletService walletService) {
        this.walletService = walletService;
    }

    @KafkaListener(
            topics = TopicNames.ORDER_STATUS_UPDATED,
            groupId = "wallet-service-reservations",
            properties = "spring.json.value.default.type=com.example.trading.common.event.OrderStatusEvent"
    )
    public void releaseTerminalReservations(OrderStatusEvent event) {
        walletService.releaseTerminalReservation(event);
    }
}
