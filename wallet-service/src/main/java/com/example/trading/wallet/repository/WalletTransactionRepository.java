package com.example.trading.wallet.repository;

import com.example.trading.wallet.model.WalletTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID> {
}
