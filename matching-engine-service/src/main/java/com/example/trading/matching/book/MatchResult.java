package com.example.trading.matching.book;

import com.example.trading.common.event.*;
import java.util.List;

public record MatchResult(
        List<TradeExecutedEvent> trades,
        List<OrderStatusEvent> orderStatuses,
        MarketDepthEvent depth
) {
}
