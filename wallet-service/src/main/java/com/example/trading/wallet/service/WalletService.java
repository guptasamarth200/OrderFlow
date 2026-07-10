package com.example.trading.wallet.service;

import com.example.trading.common.dto.ReservationStatus;
import com.example.trading.common.dto.OrderStatus;
import com.example.trading.common.event.OrderStatusEvent;
import com.example.trading.common.event.TradeExecutedEvent;
import com.example.trading.wallet.dto.BalanceRequest;
import com.example.trading.wallet.dto.ReserveRequest;
import com.example.trading.wallet.model.*;
import com.example.trading.wallet.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class WalletService {
    private final WalletRepository wallets;
    private final WalletTransactionRepository transactions;
    private final BalanceReservationRepository reservations;

    public WalletService(WalletRepository wallets, WalletTransactionRepository transactions, BalanceReservationRepository reservations) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.reservations = reservations;
    }

    public List<Wallet> balances(UUID userId) {
        return wallets.findByUserId(userId);
    }

    @Transactional
    public Wallet deposit(BalanceRequest request) {
        Wallet wallet = lockOrCreate(request.userId(), request.asset());
        wallet.setAvailable(wallet.getAvailable().add(request.amount()));
        audit(request.userId(), request.asset(), request.amount(), BigDecimal.ZERO, "DEPOSIT", null);
        return wallet;
    }

    @Transactional
    public Wallet withdraw(BalanceRequest request) {
        Wallet wallet = lockExisting(request.userId(), request.asset());
        ensure(wallet.getAvailable().compareTo(request.amount()) >= 0, "insufficient funds");
        wallet.setAvailable(wallet.getAvailable().subtract(request.amount()));
        audit(request.userId(), request.asset(), request.amount().negate(), BigDecimal.ZERO, "WITHDRAW", null);
        return wallet;
    }

    @Transactional
    public BalanceReservation reserve(ReserveRequest request) {
        reservations.findByOrderId(request.orderId()).ifPresent(existing -> { throw new IllegalArgumentException("reservation already exists"); });
        Wallet wallet = lockExisting(request.userId(), request.asset());
        ensure(wallet.getAvailable().compareTo(request.amount()) >= 0, "insufficient funds");
        wallet.setAvailable(wallet.getAvailable().subtract(request.amount()));
        wallet.setReserved(wallet.getReserved().add(request.amount()));
        BalanceReservation reservation = new BalanceReservation();
        reservation.setUserId(request.userId());
        reservation.setOrderId(request.orderId());
        reservation.setAsset(request.asset());
        reservation.setAmount(request.amount());
        audit(request.userId(), request.asset(), request.amount().negate(), request.amount(), "RESERVE", request.orderId());
        return reservations.save(reservation);
    }

    @Transactional
    public void release(UUID orderId) {
        BalanceReservation reservation = reservations.findByOrderId(orderId).orElseThrow();
        if (reservation.getStatus() != ReservationStatus.RESERVED) {
            return;
        }
        if (reservation.getAmount().signum() == 0) {
            reservation.setStatus(ReservationStatus.RELEASED);
            return;
        }
        Wallet wallet = lockExisting(reservation.getUserId(), reservation.getAsset());
        wallet.setReserved(wallet.getReserved().subtract(reservation.getAmount()));
        wallet.setAvailable(wallet.getAvailable().add(reservation.getAmount()));
        reservation.setStatus(ReservationStatus.RELEASED);
        audit(reservation.getUserId(), reservation.getAsset(), reservation.getAmount(), reservation.getAmount().negate(), "RELEASE", orderId);
    }

    @Transactional
    public void releaseTerminalReservation(OrderStatusEvent event) {
        if (event.status() == OrderStatus.FILLED || event.status() == OrderStatus.CANCELLED || event.status() == OrderStatus.REJECTED) {
            reservations.findByOrderId(event.orderId()).ifPresent(reservation -> release(event.orderId()));
        }
    }

    @Transactional
    public void applyTrade(TradeExecutedEvent event) {
        String baseAsset = baseAsset(event.symbol());
        String quoteAsset = quoteAsset(event.symbol());
        BigDecimal notional = event.quantity().multiply(event.price());

        Wallet buyerQuote = lockExisting(event.buyerUserId(), quoteAsset);
        Wallet buyerBase = lockOrCreate(event.buyerUserId(), baseAsset);
        consumeReservation(event.buyOrderId(), event.buyerUserId(), quoteAsset, notional);
        buyerQuote.setReserved(buyerQuote.getReserved().subtract(notional));
        buyerBase.setAvailable(buyerBase.getAvailable().add(event.quantity()));
        audit(event.buyerUserId(), quoteAsset, BigDecimal.ZERO, notional.negate(), "TRADE_BUY_QUOTE", event.tradeId());
        audit(event.buyerUserId(), baseAsset, event.quantity(), BigDecimal.ZERO, "TRADE_BUY_BASE", event.tradeId());

        Wallet sellerBase = lockExisting(event.sellerUserId(), baseAsset);
        Wallet sellerQuote = lockOrCreate(event.sellerUserId(), quoteAsset);
        consumeReservation(event.sellOrderId(), event.sellerUserId(), baseAsset, event.quantity());
        sellerBase.setReserved(sellerBase.getReserved().subtract(event.quantity()));
        sellerQuote.setAvailable(sellerQuote.getAvailable().add(notional));
        audit(event.sellerUserId(), baseAsset, BigDecimal.ZERO, event.quantity().negate(), "TRADE_SELL_BASE", event.tradeId());
        audit(event.sellerUserId(), quoteAsset, notional, BigDecimal.ZERO, "TRADE_SELL_QUOTE", event.tradeId());
    }

    private Wallet lockOrCreate(UUID userId, String asset) {
        return wallets.lockByUserIdAndAsset(userId, asset).orElseGet(() -> {
            Wallet wallet = new Wallet();
            wallet.setUserId(userId);
            wallet.setAsset(asset.toUpperCase());
            return wallets.saveAndFlush(wallet);
        });
    }

    private Wallet lockExisting(UUID userId, String asset) {
        return wallets.lockByUserIdAndAsset(userId, asset.toUpperCase()).orElseThrow(() -> new IllegalArgumentException("wallet not found"));
    }

    private String baseAsset(String symbol) { return symbol.split("-")[0]; }
    private String quoteAsset(String symbol) { return symbol.split("-")[1]; }

    private void consumeReservation(UUID orderId, UUID userId, String asset, BigDecimal amount) {
        BalanceReservation reservation = reservations.findByOrderId(orderId)
                .orElseThrow(() -> new IllegalArgumentException("reservation not found for order " + orderId));
        ensure(reservation.getUserId().equals(userId), "reservation user mismatch");
        ensure(reservation.getAsset().equalsIgnoreCase(asset), "reservation asset mismatch");
        ensure(reservation.getAmount().compareTo(amount) >= 0, "reservation underflow");
        reservation.setAmount(reservation.getAmount().subtract(amount));
    }

    private void audit(UUID userId, String asset, BigDecimal availableDelta, BigDecimal reservedDelta, String reason, UUID referenceId) {
        WalletTransaction tx = new WalletTransaction();
        tx.setUserId(userId);
        tx.setAsset(asset.toUpperCase());
        tx.setAvailableDelta(availableDelta);
        tx.setReservedDelta(reservedDelta);
        tx.setReason(reason);
        tx.setReferenceId(referenceId);
        tx.setCreatedAt(Instant.now());
        transactions.save(tx);
    }

    private void ensure(boolean expression, String message) {
        if (!expression) {
            throw new IllegalArgumentException(message);
        }
    }
}
