package com.example.trading.notification.service;

import com.example.trading.common.event.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    public void orderStatus(OrderStatusEvent event) {
        log.info("notification user={} order={} status={} reason={}", event.userId(), event.orderId(), event.status(), event.reason());
    }

    public void trade(TradeExecutedEvent event) {
        log.info("trade notification symbol={} trade={} qty={} price={}", event.symbol(), event.tradeId(), event.quantity(), event.price());
    }
}
