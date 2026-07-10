package com.example.trading.matching.book;

import com.example.trading.common.dto.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderBookTest {
    @Test
    void matchesStrictPriceTimePriorityWithPartialFill() {
        OrderBook book = new OrderBook("BTC-USD");
        UUID seller1 = UUID.randomUUID();
        UUID seller2 = UUID.randomUUID();
        book.add(order(seller1, OrderSide.SELL, "100.00", "1.00"));
        book.add(order(seller2, OrderSide.SELL, "100.00", "2.00"));

        MatchResult result = book.add(order(UUID.randomUUID(), OrderSide.BUY, "101.00", "2.50"));

        assertThat(result.trades()).hasSize(2);
        assertThat(result.trades().get(0).sellerUserId()).isEqualTo(seller1);
        assertThat(result.trades().get(0).quantity()).isEqualByComparingTo("1.00");
        assertThat(result.trades().get(1).sellerUserId()).isEqualTo(seller2);
        assertThat(result.trades().get(1).quantity()).isEqualByComparingTo("1.50");
        assertThat(result.depth().asks().getFirst().quantity()).isEqualByComparingTo("0.50");
    }

    @Test
    void marketRemainderIsCancelledInsteadOfRested() {
        OrderBook book = new OrderBook("ETH-USD");
        MatchResult result = book.add(new BookOrder(UUID.randomUUID(), UUID.randomUUID(), "ETH-USD", OrderSide.BUY, OrderType.MARKET, BigDecimal.valueOf(2000), BigDecimal.ONE, Instant.now()));
        assertThat(result.depth().bids()).isEmpty();
        assertThat(result.orderStatuses()).anyMatch(event -> event.status() == OrderStatus.CANCELLED);
    }

    @Test
    void unauthorizedCancelDoesNotRemoveOrderIndex() {
        OrderBook book = new OrderBook("BTC-USD");
        UUID owner = UUID.randomUUID();
        BookOrder resting = order(owner, OrderSide.SELL, "100.00", "1.00");
        book.add(resting);

        assertThat(book.cancel(resting.orderId(), UUID.randomUUID())).isEmpty();
        assertThat(book.cancel(resting.orderId(), owner)).isPresent();
    }

    @Test
    void selfTradePreventionCancelsIncomingRemainderWithoutCrossingBook() {
        OrderBook book = new OrderBook("BTC-USD");
        UUID user = UUID.randomUUID();
        book.add(order(user, OrderSide.SELL, "100.00", "1.00"));

        MatchResult result = book.add(order(user, OrderSide.BUY, "101.00", "1.00"));

        assertThat(result.trades()).isEmpty();
        assertThat(result.orderStatuses()).anyMatch(event -> event.status() == OrderStatus.CANCELLED);
        assertThat(result.depth().bids()).isEmpty();
        assertThat(result.depth().asks()).hasSize(1);
    }

    private BookOrder order(UUID userId, OrderSide side, String price, String qty) {
        return new BookOrder(UUID.randomUUID(), userId, "BTC-USD", side, OrderType.LIMIT, new BigDecimal(price), new BigDecimal(qty), Instant.now());
    }
}
