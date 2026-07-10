package com.example.trading.order.repository;

import com.example.trading.order.model.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {
    Optional<IdempotencyKey> findByUserIdAndKey(UUID userId, String key);
}
