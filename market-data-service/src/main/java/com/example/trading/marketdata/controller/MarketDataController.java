package com.example.trading.marketdata.controller;

import com.example.trading.common.event.*;
import com.example.trading.marketdata.model.Ticker;
import com.example.trading.marketdata.service.MarketDataService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/market-data")
public class MarketDataController {
    private final MarketDataService service;

    public MarketDataController(MarketDataService service) {
        this.service = service;
    }

    @GetMapping("/ticker/{symbol}")
    public Ticker ticker(@PathVariable String symbol) {
        return service.ticker(symbol);
    }

    @GetMapping("/order-book/{symbol}")
    public MarketDepthEvent orderBook(@PathVariable String symbol) {
        return service.depth(symbol);
    }

    @GetMapping("/depth/{symbol}")
    public MarketDepthEvent depth(@PathVariable String symbol) {
        return service.depth(symbol);
    }

    @GetMapping("/trades/{symbol}")
    public List<TradeExecutedEvent> recentTrades(@PathVariable String symbol) {
        return service.recentTrades(symbol);
    }
}
