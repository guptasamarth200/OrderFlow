package com.example.trading.matching.book;

import com.example.trading.common.dto.*;
import com.example.trading.common.event.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

public class OrderBook {
    private final String symbol;
    private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> bids = new TreeMap<>(Comparator.reverseOrder());
    private final TreeMap<BigDecimal, ArrayDeque<BookOrder>> asks = new TreeMap<>();
    private final Map<UUID, RestingOrderLocation> orderIndex = new HashMap<>();

    public OrderBook(String symbol) {
        this.symbol = symbol;
    }

    public synchronized MatchResult add(BookOrder incoming) {
        List<TradeExecutedEvent> trades = new ArrayList<>();
        List<OrderStatusEvent> statuses = new ArrayList<>();
        TreeMap<BigDecimal, ArrayDeque<BookOrder>> opposite = incoming.side() == OrderSide.BUY ? asks : bids;
        boolean blockedBySelfTrade = false;
        while (incoming.remainingQuantity().signum() > 0 && !opposite.isEmpty() && crosses(incoming, opposite.firstKey())) {
            BigDecimal matchPrice = opposite.firstKey();
            ArrayDeque<BookOrder> queue = opposite.firstEntry().getValue();
            BookOrder resting = queue.peekFirst();
            if (resting == null) {
                opposite.pollFirstEntry();
                continue;
            }
            if (resting.userId().equals(incoming.userId())) {
                blockedBySelfTrade = true;
                break;
            }
            BigDecimal qty = incoming.remainingQuantity().min(resting.remainingQuantity());
            incoming.fill(qty);
            resting.fill(qty);
            UUID buyOrderId = incoming.side() == OrderSide.BUY ? incoming.orderId() : resting.orderId();
            UUID sellOrderId = incoming.side() == OrderSide.SELL ? incoming.orderId() : resting.orderId();
            UUID buyerId = incoming.side() == OrderSide.BUY ? incoming.userId() : resting.userId();
            UUID sellerId = incoming.side() == OrderSide.SELL ? incoming.userId() : resting.userId();
            trades.add(new TradeExecutedEvent(UUID.randomUUID(), symbol, buyOrderId, sellOrderId, buyerId, sellerId, qty, matchPrice, Instant.now()));
            statuses.add(status(resting));
            if (resting.filled()) {
                queue.removeFirst();
                orderIndex.remove(resting.orderId());
            }
            if (queue.isEmpty()) {
                opposite.pollFirstEntry();
            }
        }
        if (blockedBySelfTrade) {
            statuses.add(new OrderStatusEvent(UUID.randomUUID(), incoming.orderId(), incoming.userId(), symbol, OrderStatus.CANCELLED, incoming.originalQuantity().subtract(incoming.remainingQuantity()), incoming.remainingQuantity(), "self-trade prevention cancelled incoming remainder", Instant.now()));
        } else {
            statuses.add(status(incoming));
        }
        if (!blockedBySelfTrade && incoming.remainingQuantity().signum() > 0 && incoming.type() == OrderType.LIMIT) {
            TreeMap<BigDecimal, ArrayDeque<BookOrder>> sameSide = incoming.side() == OrderSide.BUY ? bids : asks;
            sameSide.computeIfAbsent(incoming.price(), ignored -> new ArrayDeque<>()).addLast(incoming);
            orderIndex.put(incoming.orderId(), new RestingOrderLocation(incoming.price(), incoming.side()));
        }
        if (!blockedBySelfTrade && incoming.remainingQuantity().signum() > 0 && incoming.type() == OrderType.MARKET) {
            statuses.add(new OrderStatusEvent(UUID.randomUUID(), incoming.orderId(), incoming.userId(), symbol, OrderStatus.CANCELLED, incoming.originalQuantity().subtract(incoming.remainingQuantity()), incoming.remainingQuantity(), "unfilled market remainder cancelled", Instant.now()));
        }
        return new MatchResult(trades, statuses, depth(10));
    }

    public synchronized Optional<OrderStatusEvent> cancel(UUID orderId, UUID userId) {
        RestingOrderLocation location = orderIndex.get(orderId);
        if (location == null) {
            return Optional.empty();
        }
        TreeMap<BigDecimal, ArrayDeque<BookOrder>> book = location.side == OrderSide.BUY ? bids : asks;
        ArrayDeque<BookOrder> queue = book.get(location.price);
        if (queue == null) {
            return Optional.empty();
        }
        Iterator<BookOrder> iterator = queue.iterator();
        while (iterator.hasNext()) {
            BookOrder order = iterator.next();
            if (order.orderId().equals(orderId) && order.userId().equals(userId)) {
                iterator.remove();
                orderIndex.remove(orderId);
                if (queue.isEmpty()) {
                    book.remove(location.price);
                }
                return Optional.of(new OrderStatusEvent(UUID.randomUUID(), orderId, userId, symbol, OrderStatus.CANCELLED, order.originalQuantity().subtract(order.remainingQuantity()), order.remainingQuantity(), "cancelled by user", Instant.now()));
            }
        }
        return Optional.empty();
    }

    public synchronized MarketDepthEvent depth(int levels) {
        return new MarketDepthEvent(symbol, levels(bids, levels), levels(asks, levels), Instant.now());
    }

    private List<MarketDepthEvent.PriceLevel> levels(TreeMap<BigDecimal, ArrayDeque<BookOrder>> book, int maxLevels) {
        return book.entrySet().stream()
                .limit(maxLevels)
                .map(entry -> new MarketDepthEvent.PriceLevel(entry.getKey(), entry.getValue().stream().map(BookOrder::remainingQuantity).reduce(BigDecimal.ZERO, BigDecimal::add)))
                .toList();
    }

    private boolean crosses(BookOrder incoming, BigDecimal bestOppositePrice) {
        if (incoming.type() == OrderType.MARKET) {
            return true;
        }
        return incoming.side() == OrderSide.BUY
                ? incoming.price().compareTo(bestOppositePrice) >= 0
                : incoming.price().compareTo(bestOppositePrice) <= 0;
    }

    private OrderStatusEvent status(BookOrder order) {
        BigDecimal filled = order.originalQuantity().subtract(order.remainingQuantity());
        OrderStatus status = order.remainingQuantity().signum() == 0 ? OrderStatus.FILLED : filled.signum() == 0 ? OrderStatus.NEW : OrderStatus.PARTIALLY_FILLED;
        return new OrderStatusEvent(UUID.randomUUID(), order.orderId(), order.userId(), symbol, status, filled, order.remainingQuantity(), null, Instant.now());
    }

    private record RestingOrderLocation(BigDecimal price, OrderSide side) {
    }
}
