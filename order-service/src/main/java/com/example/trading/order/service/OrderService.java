package com.example.trading.order.service;

import com.example.trading.common.dto.*;
import com.example.trading.common.event.*;
import com.example.trading.order.dto.*;
import com.example.trading.order.model.*;
import com.example.trading.order.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final OrderEventRepository events;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final WebClient webClient;

    public OrderService(OrderRepository orders, OrderEventRepository events, IdempotencyKeyRepository idempotencyKeys, KafkaTemplate<String, Object> kafkaTemplate, WebClient.Builder webClientBuilder, @Value("${wallet.service.url:http://localhost:8082}") String walletUrl) {
        this.orders = orders;
        this.events = events;
        this.idempotencyKeys = idempotencyKeys;
        this.kafkaTemplate = kafkaTemplate;
        this.webClient = webClientBuilder.baseUrl(walletUrl).build();
    }

    @Transactional
    public OrderResponse place(PlaceOrderRequest request) {
        idempotencyKeys.findByUserIdAndKey(request.userId(), request.idempotencyKey())
                .flatMap(key -> orders.findById(key.getOrderId()))
                .ifPresent(existing -> { throw new DuplicateOrderException(toResponse(existing)); });
        validate(request);
        OrderEntity order = new OrderEntity();
        order.setUserId(request.userId());
        order.setSymbol(request.symbol().toUpperCase());
        order.setSide(request.side());
        order.setType(request.type());
        order.setQuantity(request.quantity());
        order.setPrice(request.price());
        orders.save(order);
        record(order.getId(), OrderStatus.NEW, "accepted");
        IdempotencyKey key = new IdempotencyKey();
        key.setUserId(request.userId());
        key.setKey(request.idempotencyKey());
        key.setOrderId(order.getId());
        idempotencyKeys.save(key);
        reserveFunds(order);
        kafkaTemplate.send(TopicNames.ORDER_CREATED, order.getSymbol(), new OrderCommand(order.getId(), order.getUserId(), order.getSymbol(), order.getSide(), order.getType(), order.getQuantity(), order.getPrice(), order.getCreatedAt()));
        return toResponse(order);
    }

    @Transactional
    public void cancel(UUID orderId, UUID userId) {
        OrderEntity order = orders.findById(orderId).orElseThrow();
        if (!order.getUserId().equals(userId)) {
            throw new IllegalArgumentException("cannot cancel another user's order");
        }
        kafkaTemplate.send(TopicNames.ORDER_CANCELLED, order.getSymbol(), new CancelOrderCommand(orderId, userId, order.getSymbol(), Instant.now()));
    }

    public List<OrderResponse> open(UUID userId) {
        return orders.findByUserIdAndStatusIn(userId, List.of(OrderStatus.NEW, OrderStatus.PARTIALLY_FILLED)).stream().map(this::toResponse).toList();
    }

    public List<OrderResponse> history(UUID userId) {
        return orders.findByUserIdOrderByCreatedAtDesc(userId).stream().map(this::toResponse).toList();
    }

    @Transactional
    public void applyStatus(OrderStatusEvent event) {
        OrderEntity order = orders.findById(event.orderId()).orElseThrow();
        order.setStatus(event.status());
        order.setFilledQuantity(event.filledQuantity());
        order.setUpdatedAt(event.occurredAt());
        record(order.getId(), event.status(), event.reason());
    }

    private void reserveFunds(OrderEntity order) {
        String asset = order.getSide() == OrderSide.BUY ? quoteAsset(order.getSymbol()) : baseAsset(order.getSymbol());
        BigDecimal amount = order.getSide() == OrderSide.BUY
                ? order.getQuantity().multiply(order.getType() == OrderType.MARKET ? order.getPrice() : order.getPrice())
                : order.getQuantity();
        webClient.post().uri("/wallet/reserve")
                .bodyValue(Map.of("userId", order.getUserId(), "orderId", order.getId(), "asset", asset, "amount", amount))
                .retrieve()
                .toBodilessEntity()
                .block();
    }

    private String baseAsset(String symbol) { return symbol.split("-")[0]; }
    private String quoteAsset(String symbol) { return symbol.split("-")[1]; }

    private void validate(PlaceOrderRequest request) {
        if (!request.symbol().matches("[A-Z0-9]{2,12}-[A-Z0-9]{2,12}")) {
            throw new IllegalArgumentException("symbol must look like BTC-USD");
        }
        if (request.type() == OrderType.LIMIT && request.price() == null) {
            throw new IllegalArgumentException("limit order requires price");
        }
        if (request.type() == OrderType.MARKET && request.side() == OrderSide.BUY && request.price() == null) {
            throw new IllegalArgumentException("market buy requires a max notional price guard");
        }
    }

    private void record(UUID orderId, OrderStatus status, String reason) {
        OrderEventEntity event = new OrderEventEntity();
        event.setOrderId(orderId);
        event.setStatus(status);
        event.setReason(reason);
        events.save(event);
    }

    private OrderResponse toResponse(OrderEntity order) {
        return new OrderResponse(order.getId(), order.getUserId(), order.getSymbol(), order.getSide(), order.getType(), order.getQuantity(), order.getPrice(), order.getFilledQuantity(), order.getStatus(), order.getCreatedAt());
    }

    public static class DuplicateOrderException extends RuntimeException {
        private final OrderResponse response;
        public DuplicateOrderException(OrderResponse response) { this.response = response; }
        public OrderResponse response() { return response; }
    }
}
