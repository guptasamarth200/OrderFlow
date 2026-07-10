package com.example.trading.order.repository;

import com.example.trading.order.model.OrderEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface OrderEventRepository extends JpaRepository<OrderEventEntity, UUID> {
}
