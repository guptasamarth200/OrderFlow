package com.example.trading.matching.service;

import com.example.trading.common.event.*;
import com.example.trading.matching.book.*;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MatchingEngineService {
    private final Map<String, OrderBook> books = new ConcurrentHashMap<>();
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public MatchingEngineService(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    public void accept(OrderCommand command) {
        OrderBook book = books.computeIfAbsent(command.symbol(), OrderBook::new);
        BookOrder order = new BookOrder(command.orderId(), command.userId(), command.symbol(), command.side(), command.type(), command.price(), command.quantity(), command.createdAt());
        publish(book.add(order));
    }

    public void cancel(CancelOrderCommand command) {
        OrderBook book = books.computeIfAbsent(command.symbol(), OrderBook::new);
        book.cancel(command.orderId(), command.userId())
                .ifPresent(event -> kafkaTemplate.send(TopicNames.ORDER_STATUS_UPDATED, command.symbol(), event));
        kafkaTemplate.send(TopicNames.MARKET_DATA_UPDATED, command.symbol(), book.depth(10));
    }

    private void publish(MatchResult result) {
        result.trades().forEach(trade -> kafkaTemplate.send(TopicNames.TRADE_EXECUTED, trade.symbol(), trade));
        result.orderStatuses().forEach(status -> kafkaTemplate.send(TopicNames.ORDER_STATUS_UPDATED, status.symbol(), status));
        kafkaTemplate.send(TopicNames.MARKET_DATA_UPDATED, result.depth().symbol(), result.depth());
    }
}
