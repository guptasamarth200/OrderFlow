package com.example.trading.order.repository;

import com.example.trading.common.dto.OrderStatus;
import com.example.trading.order.model.OrderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {
    List<OrderEntity> findByUserIdAndStatusIn(UUID userId, Collection<OrderStatus> statuses);
    List<OrderEntity> findByUserIdOrderByCreatedAtDesc(UUID userId);
}
