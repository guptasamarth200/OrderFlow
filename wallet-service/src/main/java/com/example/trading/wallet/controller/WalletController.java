package com.example.trading.wallet.controller;

import com.example.trading.wallet.dto.*;
import com.example.trading.wallet.model.*;
import com.example.trading.wallet.service.WalletService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/wallet")
public class WalletController {
    private final WalletService walletService;

    public WalletController(WalletService walletService) {
        this.walletService = walletService;
    }

    @GetMapping("/{userId}")
    public List<Wallet> balances(@PathVariable UUID userId) {
        return walletService.balances(userId);
    }

    @PostMapping("/deposit")
    public Wallet deposit(@Valid @RequestBody BalanceRequest request) {
        return walletService.deposit(request);
    }

    @PostMapping("/withdraw")
    public Wallet withdraw(@Valid @RequestBody BalanceRequest request) {
        return walletService.withdraw(request);
    }

    @PostMapping("/reserve")
    public BalanceReservation reserve(@Valid @RequestBody ReserveRequest request) {
        return walletService.reserve(request);
    }

    @PostMapping("/release/{orderId}")
    public void release(@PathVariable UUID orderId) {
        walletService.release(orderId);
    }
}
