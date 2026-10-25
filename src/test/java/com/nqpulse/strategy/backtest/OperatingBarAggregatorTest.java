package com.nqpulse.strategy.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

class OperatingBarAggregatorTest {

    @Test
    void timeframeOneEmitsEveryBarUnchanged() {
        OperatingBarAggregator agg = new OperatingBarAggregator(1);

        assertNull(agg.accept(bar(0L, 10, 12, 9, 11)));
        Bar first = agg.accept(bar(60_000L, 11, 13, 10, 12));
        assertEquals(0L, first.windowStart());
        assertEquals(10.0, first.open());
        assertEquals(12.0, first.high());
        assertEquals(9.0, first.low());
        assertEquals(11.0, first.close());

        Bar last = agg.flush();
        assertEquals(60_000L, last.windowStart());
        assertEquals(12.0, last.close());
    }

    @Test
    void fifteenMinuteBucketRollsUpOhlcvAndFiresOnBoundary() {
        OperatingBarAggregator agg = new OperatingBarAggregator(15);

        for (int i = 0; i < 15; i++) {
            assertNull(agg.accept(bar(i * 60_000L, 100 + i, 100 + i + 5, 100 + i - 5, 100 + i + 1, 2)));
        }

        Bar completed = agg.accept(bar(15 * 60_000L, 200, 201, 199, 200, 2));
        assertEquals(0L, completed.windowStart());
        assertEquals(15 * 60_000L, completed.windowEnd());
        assertEquals(100.0, completed.open());
        assertEquals(119.0, completed.high());
        assertEquals(95.0, completed.low());
        assertEquals(115.0, completed.close());
        assertEquals(30L, completed.volume());
        assertEquals(30, completed.tickCount());
    }

    @Test
    void flushEmitsPartialBucketThenNull() {
        OperatingBarAggregator agg = new OperatingBarAggregator(5);

        agg.accept(bar(0L, 10, 10, 10, 10));
        agg.accept(bar(60_000L, 11, 11, 11, 11));

        Bar partial = agg.flush();
        assertEquals(0L, partial.windowStart());
        assertEquals(11.0, partial.close());
        assertNull(agg.flush());
    }

    @Test
    void emptyStreamFlushesToNull() {
        assertNull(new OperatingBarAggregator(15).flush());
    }

    private static Bar bar(long windowStart, double o, double h, double l, double c) {
        return bar(windowStart, o, h, l, c, 0);
    }

    private static Bar bar(long windowStart, double o, double h, double l, double c, long volume) {
        return new Bar("NIFTY", windowStart, windowStart + 60_000L, o, h, l, c, volume, (int) volume);
    }
}
