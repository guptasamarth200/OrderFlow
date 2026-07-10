package com.example.trading.wallet.repository;

import com.example.trading.wallet.model.Wallet;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {
    List<Wallet> findByUserId(UUID userId);
    Optional<Wallet> findByUserIdAndAsset(UUID userId, String asset);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.userId = :userId and w.asset = :asset")
    Optional<Wallet> lockByUserIdAndAsset(@Param("userId") UUID userId, @Param("asset") String asset);
}
