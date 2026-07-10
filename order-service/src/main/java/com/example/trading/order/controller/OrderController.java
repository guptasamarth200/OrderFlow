package com.example.trading.order.controller;

import com.example.trading.order.dto.*;
import com.example.trading.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public OrderResponse place(@Valid @RequestBody PlaceOrderRequest request) {
        try {
            return orderService.place(request);
        } catch (OrderService.DuplicateOrderException duplicate) {
            return duplicate.response();
        }
    }

    @DeleteMapping("/{orderId}")
    public void cancel(@PathVariable UUID orderId, @RequestParam UUID userId) {
        orderService.cancel(orderId, userId);
    }

    @GetMapping("/open")
    public List<OrderResponse> open(@RequestParam UUID userId) {
        return orderService.open(userId);
    }

    @GetMapping("/history")
    public List<OrderResponse> history(@RequestParam UUID userId) {
        return orderService.history(userId);
    }
}
