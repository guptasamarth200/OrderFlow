package com.example.trading.trade.repository;

import com.example.trading.trade.model.TradeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface TradeRepository extends JpaRepository<TradeEntity, UUID> {
    List<TradeEntity> findTop100BySymbolOrderByExecutedAtDesc(String symbol);
    List<TradeEntity> findByBuyerUserIdOrSellerUserIdOrderByExecutedAtDesc(UUID buyerUserId, UUID sellerUserId);
}
