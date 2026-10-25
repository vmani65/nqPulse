package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

class BarAggregatorTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;

    private static long ist(int hour, int minute) {
        return ZonedDateTime.of(2024, 1, 2, hour, minute, 0, 0, IST).toInstant().toEpochMilli();
    }

    private static Bar oneMin(int hour, int minute, double open, double high, double low, double close, long vol) {
        long start = ist(hour, minute);
        return new Bar("NIFTY", start, start + 60_000, open, high, low, close, vol, 1);
    }

    @Test
    void aggregatesOhlcvOverTheBucketAndEmitsOnTheNextBucket() {
        BarAggregator agg = new BarAggregator(5);
        assertNull(agg.accept(oneMin(9, 15, 100, 101, 99, 100, 10)));
        assertNull(agg.accept(oneMin(9, 16, 100, 102, 98, 101, 10)));
        assertNull(agg.accept(oneMin(9, 17, 101, 103, 100, 102, 10)));
        assertNull(agg.accept(oneMin(9, 18, 102, 102, 101, 101, 10)));
        assertNull(agg.accept(oneMin(9, 19, 101, 104, 97, 103, 10)));

        Bar bar = agg.accept(oneMin(9, 20, 103, 103, 103, 103, 10));
        assertEquals(ist(9, 15), bar.windowStart());
        assertEquals(ist(9, 20), bar.windowEnd());
        assertEquals(100, bar.open(), TOL);
        assertEquals(104, bar.high(), TOL);
        assertEquals(97, bar.low(), TOL);
        assertEquals(103, bar.close(), TOL);
        assertEquals(50, bar.volume());
    }

    @Test
    void hourlyBucketIsAlignedToTheIstTopOfHourWithAPartialFirstHour() {
        BarAggregator agg = new BarAggregator(60);
        agg.accept(oneMin(9, 15, 100, 105, 95, 101, 1));
        agg.accept(oneMin(9, 30, 101, 106, 100, 102, 1));
        agg.accept(oneMin(9, 45, 102, 104, 99, 103, 1));

        Bar hour = agg.accept(oneMin(10, 0, 103, 103, 103, 103, 1));
        assertEquals(ist(9, 0), hour.windowStart());
        assertEquals(ist(10, 0), hour.windowEnd());
        assertEquals(100, hour.open(), TOL);
        assertEquals(106, hour.high(), TOL);
        assertEquals(95, hour.low(), TOL);
        assertEquals(103, hour.close(), TOL);
    }

    @Test
    void bucketStartFloorsToIstHourNotUtcHour() {
        BarAggregator hourly = new BarAggregator(60);
        assertEquals(ist(9, 0), hourly.bucketStart(ist(9, 15)));
        assertEquals(ist(10, 0), hourly.bucketStart(ist(10, 30)));
    }

    @Test
    void anchoredHourlyAlignsToTheSessionOpenNotTheClockHour() {
        BarAggregator hourly = new BarAggregator(60, 15);
        assertEquals(ist(9, 15), hourly.bucketStart(ist(9, 15)));
        assertEquals(ist(9, 15), hourly.bucketStart(ist(9, 45)));
        assertEquals(ist(9, 15), hourly.bucketStart(ist(10, 0)));
        assertEquals(ist(10, 15), hourly.bucketStart(ist(10, 15)));
        assertEquals(ist(10, 15), hourly.bucketStart(ist(11, 0)));
    }

    @Test
    void tickFormBuildsTheSameBarAsDegenerateOneMinuteBars() {
        BarAggregator viaTicks = new BarAggregator(5);
        BarAggregator viaBars = new BarAggregator(5);
        double[] prices = {100, 102, 99, 101, 103};
        for (int i = 0; i < prices.length; i++) {
            long t = ist(9, 15) + i * 50_000L;
            assertNull(viaTicks.accept("NIFTY", t, prices[i], 3));
            assertNull(viaBars.accept(new Bar("NIFTY", t, t + 1, prices[i], prices[i], prices[i], prices[i], 3, 1)));
        }

        Bar fromTicks = viaTicks.accept("NIFTY", ist(9, 20), 104, 1);
        Bar fromBars = viaBars.accept(new Bar("NIFTY", ist(9, 20), ist(9, 20) + 1, 104, 104, 104, 104, 1, 1));
        assertEquals(fromBars, fromTicks);
        assertEquals(ist(9, 15), fromTicks.windowStart());
        assertEquals(100, fromTicks.open(), TOL);
        assertEquals(103, fromTicks.high(), TOL);
        assertEquals(99, fromTicks.low(), TOL);
        assertEquals(103, fromTicks.close(), TOL);
        assertEquals(15, fromTicks.volume());
        assertEquals(5, fromTicks.tickCount());
    }

    @Test
    void flushEmitsTheFinalPartialBucket() {
        BarAggregator agg = new BarAggregator(5);
        agg.accept(oneMin(9, 15, 100, 101, 99, 100, 10));
        agg.accept(oneMin(9, 16, 100, 102, 98, 101, 10));

        Bar bar = agg.flush();
        assertEquals(ist(9, 15), bar.windowStart());
        assertEquals(100, bar.open(), TOL);
        assertEquals(102, bar.high(), TOL);
        assertEquals(98, bar.low(), TOL);
        assertEquals(101, bar.close(), TOL);
        assertEquals(20, bar.volume());
    }

    @Test
    void flushReturnsNullWhenNothingAccumulated() {
        assertNull(new BarAggregator(15).flush());
    }

    @Test
    void formingReflectsTheOpenBucketWithoutClosingIt() {
        BarAggregator agg = new BarAggregator(5);
        assertNull(agg.forming());
        agg.accept(oneMin(9, 15, 100, 101, 99, 100, 10));
        agg.accept(oneMin(9, 16, 100, 102, 98, 101, 10));

        Bar f = agg.forming();
        assertEquals(ist(9, 15), f.windowStart());
        assertEquals(100, f.open(), TOL);
        assertEquals(102, f.high(), TOL);
        assertEquals(98, f.low(), TOL);
        assertEquals(101, f.close(), TOL);
        assertEquals(20, f.volume());
        assertEquals(101, agg.forming().close(), TOL);
    }
}
