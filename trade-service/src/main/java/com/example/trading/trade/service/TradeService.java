package com.example.trading.trade.service;

import com.example.trading.common.event.TradeExecutedEvent;
import com.example.trading.trade.model.TradeEntity;
import com.example.trading.trade.repository.TradeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class TradeService {
    private final TradeRepository repository;

    public TradeService(TradeRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void persist(TradeExecutedEvent event) {
        if (repository.existsById(event.tradeId())) {
            return;
        }
        TradeEntity trade = new TradeEntity();
        trade.setId(event.tradeId());
        trade.setSymbol(event.symbol());
        trade.setBuyOrderId(event.buyOrderId());
        trade.setSellOrderId(event.sellOrderId());
        trade.setBuyerUserId(event.buyerUserId());
        trade.setSellerUserId(event.sellerUserId());
        trade.setQuantity(event.quantity());
        trade.setPrice(event.price());
        trade.setExecutedAt(event.executedAt());
        repository.save(trade);
    }

    public List<TradeEntity> recent(String symbol) {
        return repository.findTop100BySymbolOrderByExecutedAtDesc(symbol.toUpperCase());
    }

    public List<TradeEntity> userHistory(UUID userId) {
        return repository.findByBuyerUserIdOrSellerUserIdOrderByExecutedAtDesc(userId, userId);
    }
}
