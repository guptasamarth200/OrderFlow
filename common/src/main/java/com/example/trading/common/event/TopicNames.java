package com.example.trading.common.event;

public final class TopicNames {
    public static final String ORDER_CREATED = "order-created";
    public static final String ORDER_CANCELLED = "order-cancelled";
    public static final String ORDER_STATUS_UPDATED = "order-status-updated";
    public static final String TRADE_EXECUTED = "trade-executed";
    public static final String MARKET_DATA_UPDATED = "market-data-updated";
    public static final String WALLET_EVENTS = "wallet-events";
    public static final String NOTIFICATION_EVENTS = "notification-events";
    public static final String DEAD_LETTER = "trading-dead-letter";

    private TopicNames() {
    }
}
