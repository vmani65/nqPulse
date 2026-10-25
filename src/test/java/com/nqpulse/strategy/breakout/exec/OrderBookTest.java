package com.nqpulse.strategy.breakout.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.exec.StopOrder.Side;

class OrderBookTest {

    private static final long NEXT_DAY = 86_400_000L;

    @Test
    void stopTriggerDirectionMatchesItsSide() {
        assertTrue(new StopOrder("e", Side.BUY, 100).triggeredBy(100));
        assertTrue(new StopOrder("e", Side.BUY, 100).triggeredBy(101));
        assertFalse(new StopOrder("e", Side.BUY, 100).triggeredBy(99));
        assertTrue(new StopOrder("e", Side.SELL, 100).triggeredBy(100));
        assertTrue(new StopOrder("e", Side.SELL, 100).triggeredBy(99));
        assertFalse(new StopOrder("e", Side.SELL, 100).triggeredBy(101));
    }

    @Test
    void continuousIntradayCrossFillsAtTheTriggerNotTheOvershootingTick() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("entry", Side.BUY, 100.0));

        assertTrue(book.onTick(1, 99.0).isEmpty());
        List<OrderBook.Fill> fills = book.onTick(2, 102.0);

        assertEquals(100.0, fills.get(0).price(), "fills at the 100 trigger, not the 102 tick that overshot it");
    }

    @Test
    void sellStopContinuousCrossAlsoFillsAtItsTrigger() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("stop", Side.SELL, 100.0));

        assertTrue(book.onTick(1, 101.0).isEmpty());
        List<OrderBook.Fill> fills = book.onTick(2, 94.0);

        assertEquals(100.0, fills.get(0).price(), "sell stop fills at 100, not the 94 tick");
    }

    @Test
    void overnightSessionGapFillsAtTheActualTickPrice() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("entry", Side.BUY, 100.0));

        assertTrue(book.onTick(1, 99.0).isEmpty());
        List<OrderBook.Fill> fills = book.onTick(1 + NEXT_DAY, 105.0);

        assertEquals(105.0, fills.get(0).price(), "a new session opening past the level fills at the gapped tick");
    }

    @Test
    void priceAlreadyPastTheTriggerFillsAtTheMarketTick() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("entry", Side.BUY, 100.0));

        List<OrderBook.Fill> fills = book.onTick(1, 105.0);

        assertEquals(105.0, fills.get(0).price(), "armed below an already-higher market fills at the market tick");
    }

    @Test
    void anOrderFillsAtMostOnceThenIsGone() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("entry", Side.BUY, 100.0));
        book.onTick(1, 99.0);

        assertEquals(1, book.onTick(2, 100.0).size());
        assertFalse(book.has("entry"));
        assertTrue(book.onTick(3, 101.0).isEmpty());
    }

    @Test
    void placingSameRoleReplacesTheRestingOrderAndCancelRemovesIt() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("entry", Side.BUY, 100.0));
        book.place(new StopOrder("entry", Side.BUY, 120.0));

        assertTrue(book.onTick(1, 110.0).isEmpty(), "the replacement trigger (120) is not hit by 110");

        book.cancel("entry");
        assertFalse(book.has("entry"));
        assertTrue(book.onTick(2, 130.0).isEmpty());
    }

    @Test
    void noFillReturnsTheSharedEmptyListAndAnEmptyBookStillTracksTheSession() {
        OrderBook book = new OrderBook();
        assertSame(book.onTick(1, 99.0), book.onTick(2, 99.5), "the no-fill path returns the same immutable empty list");

        book.place(new StopOrder("entry", Side.BUY, 100.0));
        List<OrderBook.Fill> fills = book.onTick(3, 101.0);

        assertEquals(100.0, fills.get(0).price(), "ticks seen while the book was empty still count as the prior tick");
    }

    @Test
    void independentOrdersFillOnTheSameTickEachAtItsTrigger() {
        OrderBook book = new OrderBook();
        book.place(new StopOrder("a", Side.BUY, 100.0));
        book.place(new StopOrder("b", Side.BUY, 105.0));

        assertTrue(book.onTick(1, 90.0).isEmpty());
        List<OrderBook.Fill> fills = book.onTick(2, 106.0);

        assertEquals(2, fills.size());
        assertEquals("a", fills.get(0).order().id());
        assertEquals(100.0, fills.get(0).price());
        assertEquals("b", fills.get(1).order().id());
        assertEquals(105.0, fills.get(1).price());
    }
}
