package com.example.trading.trade.controller;

import com.example.trading.trade.model.TradeEntity;
import com.example.trading.trade.service.TradeService;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/trades")
public class TradeController {
    private final TradeService service;

    public TradeController(TradeService service) {
        this.service = service;
    }

    @GetMapping("/{symbol}")
    public List<TradeEntity> recent(@PathVariable String symbol) {
        return service.recent(symbol);
    }

    @GetMapping("/user/{userId}")
    public List<TradeEntity> userHistory(@PathVariable UUID userId) {
        return service.userHistory(userId);
    }
}
