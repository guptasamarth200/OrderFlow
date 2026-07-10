package com.example.trading.wallet.repository;

import com.example.trading.wallet.model.BalanceReservation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;
import java.util.UUID;

public interface BalanceReservationRepository extends JpaRepository<BalanceReservation, UUID> {
    Optional<BalanceReservation> findByOrderId(UUID orderId);
}
