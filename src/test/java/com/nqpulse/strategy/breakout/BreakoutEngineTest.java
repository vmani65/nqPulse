package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

class BreakoutEngineTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final double TOL = 1e-9;

    private static long ts(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, IST).toInstant().toEpochMilli();
    }

    private static Bar bar(long start, double o, double h, double l, double c, long v) {
        return new Bar("NIFTY", start, start + 900_000, o, h, l, c, v, 1);
    }

    @Test
    void vwapIsTheVolumeWeightedTypicalPriceSinceTheDayOpen() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators b1 = engine.process(bar(ts(2024, 1, 2, 9, 15), 10, 10, 10, 10, 10));
        BarIndicators b2 = engine.process(bar(ts(2024, 1, 2, 9, 30), 20, 20, 20, 20, 30));

        assertEquals(10.0, b1.vwap(), TOL);
        assertEquals(17.5, b2.vwap(), TOL);
    }

    @Test
    void atrIntradayIsTrueRangeWithFirstBarHighMinusLow() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators b1 = engine.process(bar(ts(2024, 1, 2, 9, 15), 99, 100, 98, 99, 1));
        BarIndicators b2 = engine.process(bar(ts(2024, 1, 2, 9, 30), 100, 101, 99, 100, 1));
        BarIndicators b3 = engine.process(bar(ts(2024, 1, 2, 9, 45), 104, 105, 104, 104, 1));

        assertEquals(2.0, b1.atrIntraday(), TOL);
        assertEquals(2.0, b2.atrIntraday(), TOL);
        assertEquals(5.0, b3.atrIntraday(), TOL);
    }

    @Test
    void atr14IsNullUntilSeededThenSmoothsWilder() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 14; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 101, 102, 100, 101, 1));
        }
        assertEquals(2.0, last.atr14(), TOL);

        BarIndicators spike = engine.process(bar(ts(2024, 1, 2, 9, 15) + 14 * 900_000L, 101, 117, 101, 101, 1));
        assertEquals(3.0, spike.atr14(), TOL);
    }

    @Test
    void atr14IsNaNBeforeThePeriodIsReached() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators b1 = engine.process(bar(ts(2024, 1, 2, 9, 15), 101, 102, 100, 101, 1));
        assertTrue(Double.isNaN(b1.atr14()));
    }

    @Test
    void regimeWarmsUpNeutralWithTheLongestLength() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 10; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 101, 99, 100, 1));
        }
        assertEquals(-1, last.istate());
        assertTrue(Double.isNaN(last.iPRBATR()));
        assertEquals(110, last.len());
    }

    @Test
    void lvwapEqualsTheLevelForAFlatVwapOnceTheWindowIsFull() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators atBar109 = null;
        BarIndicators atBar110 = null;
        for (int i = 0; i < 110; i++) {
            BarIndicators out = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 100, 100, 100, 1));
            if (i == 108) {
                atBar109 = out;
            }
            if (i == 109) {
                atBar110 = out;
            }
        }
        assertTrue(Double.isNaN(atBar109.lvwap()));
        assertEquals(100.0, atBar110.lvwap(), 1e-6);
    }

    @Test
    void monotonicRisingHourlyAtrDrivesTheLongRegimeAndShortestLength() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 160; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 3_600_000L, 100, 100 + (i + 1), 100, 100, 1));
        }
        assertEquals(100.0, last.iPRBATR(), TOL);
        assertEquals(1, last.istate());
        assertEquals(30, last.len());
    }

    @Test
    void monotonicFallingHourlyAtrDrivesTheNeutralRegimeAndLen60() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 160; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 3_600_000L, 100, 260 - i, 100, 100, 1));
        }
        assertEquals(0.0, last.iPRBATR(), TOL);
        assertEquals(-1, last.istate());
        assertEquals(60, last.len());
    }

    @Test
    void pctHourComesFromHhvLlvOfTheLastFourFifteenMinBars() {
        BreakoutEngine engine = new BreakoutEngine();
        long start = ts(2024, 1, 2, 9, 15);
        engine.process(bar(start, 100, 105, 95, 100, 1));
        engine.process(bar(start + 900_000L, 100, 110, 98, 100, 1));
        BarIndicators third = engine.process(bar(start + 1_800_000L, 100, 108, 90, 100, 1));
        BarIndicators fourth = engine.process(bar(start + 2_700_000L, 100, 106, 96, 100, 1));

        assertTrue(Double.isNaN(third.pctHour()));
        assertEquals(20.0, fourth.pctHour(), TOL);
    }

    @Test
    void flatPriceGivesTier1BandsAroundLvwap() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 110; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 100, 100, 100, 1));
        }
        assertEquals(0.0, last.pctHour(), TOL);
        assertEquals(107.0, last.upper(), 1e-6);
        assertEquals(10.0, last.lower(), 1e-6);
    }

    @Test
    void wideRangeGivesTier4Bands() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 110; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 110, 90, 100, 1));
        }
        assertEquals(20.0, last.pctHour(), TOL);
        assertEquals(230.0, last.upper(), 1e-6);
        assertEquals(10.0, last.lower(), 1e-6);
    }

    @Test
    void literalModeForcesPctHourToZeroRegardlessOfRange() {
        BreakoutEngine engine = new BreakoutEngine(true);
        BarIndicators last = null;
        for (int i = 0; i < 6; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 110, 90, 100, 1));
        }
        assertEquals(0.0, last.pctHour(), TOL);
    }

    @Test
    void producesNoSignalsWhileTheBandsAreStillWarmingUp() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators last = null;
        for (int i = 0; i < 20; i++) {
            last = engine.process(bar(ts(2024, 1, 2, 9, 15) + i * 900_000L, 100, 101, 99, 100, 1));
        }
        assertFalse(last.buy());
        assertFalse(last.sell());
        assertFalse(last.shortSignal());
        assertFalse(last.cover());
        assertTrue(Double.isNaN(last.iBuy2High()));
        assertTrue(Double.isNaN(last.iShort2Low()));
    }

    @Test
    void newDayResetsVwapAndCarriesPreviousDayVwap() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators day1 = engine.process(bar(ts(2024, 1, 2, 9, 15), 10, 10, 10, 10, 10));
        BarIndicators day2 = engine.process(bar(ts(2024, 1, 3, 9, 15), 20, 20, 20, 20, 10));

        assertFalse(day1.newDay());
        assertTrue(Double.isNaN(day1.yVwap()));
        assertTrue(day2.newDay());
        assertEquals(20.0, day2.vwap(), TOL);
        assertEquals(10.0, day2.yVwap(), TOL);
        assertEquals(1, day2.barsSoFarToday());
    }
}
