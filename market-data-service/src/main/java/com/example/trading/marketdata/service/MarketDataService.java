package com.example.trading.marketdata.service;

import com.example.trading.common.event.*;
import com.example.trading.marketdata.model.Ticker;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;

@Service
public class MarketDataService {
    private final ConcurrentMap<String, MarketDepthEvent> depth = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Ticker> tickers = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Deque<TradeExecutedEvent>> recentTrades = new ConcurrentHashMap<>();

    public void onDepth(MarketDepthEvent event) {
        depth.put(event.symbol(), event);
    }

    public void onTrade(TradeExecutedEvent event) {
        tickers.put(event.symbol(), new Ticker(event.symbol(), event.price(), event.quantity(), event.executedAt()));
        Deque<TradeExecutedEvent> trades = recentTrades.computeIfAbsent(event.symbol(), ignored -> new ConcurrentLinkedDeque<>());
        trades.addFirst(event);
        while (trades.size() > 100) {
            trades.pollLast();
        }
    }

    public Ticker ticker(String symbol) {
        return tickers.get(symbol.toUpperCase());
    }

    public MarketDepthEvent depth(String symbol) {
        return depth.get(symbol.toUpperCase());
    }

    public List<TradeExecutedEvent> recentTrades(String symbol) {
        return List.copyOf(recentTrades.getOrDefault(symbol.toUpperCase(), new ConcurrentLinkedDeque<>()));
    }
}
