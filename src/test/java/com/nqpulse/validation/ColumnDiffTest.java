package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.BarIndicators;

class ColumnDiffTest {

    private static BarIndicators clean() {
        return new BarIndicators(
                1000L, 100.0, 101.0, 99.0, 100.5, 500L,
                false, false, 5, 0L,
                100.2, 99.8, 1.5, 2.0,
                42.0, 41.0,
                -1, 0.0, 60, 100.1,
                4.0, 4.0, 0.0, 108.6, 8.6,
                false, false, false,
                true, false, 101.0, 99.0,
                false, false, false, false, false, false);
    }

    private static Map<String, Double> matchingCols() {
        Map<String, Double> c = new HashMap<>();
        c.put("open", 100.0);
        c.put("high", 101.0);
        c.put("low", 99.0);
        c.put("close", 100.5);
        c.put("volume", 500.0);
        c.put("bars_so_far_today", 5.0);
        c.put("startbar", 0.0);
        c.put("newday", 0.0);
        c.put("newmonth", 0.0);
        c.put("vwap", 100.2);
        c.put("yvwap", 99.8);
        c.put("atrIntraday", 1.5);
        c.put("ATR14", 2.0);
        c.put("iHATR", 42.0);
        c.put("iHLR", 41.0);
        c.put("iBuy", 0.0);
        c.put("iBuy2", 0.0);
        c.put("iShort2", 0.0);
        c.put("istate", -1.0);
        c.put("iPRBATR", 0.0);
        c.put("len", 60.0);
        c.put("lvwap", 100.1);
        c.put("h_hour", 4.0);
        c.put("l_hour", 4.0);
        c.put("pct_hour", 0.0);
        c.put("upper", 108.6);
        c.put("lower", 8.6);
        c.put("iBuyPos", 1.0);
        c.put("iShortPos", 0.0);
        c.put("iBuy2High", 101.0);
        c.put("iShort2Low", 99.0);
        c.put("StopLong", 0.0);
        c.put("StopShort", 0.0);
        c.put("Buy_final", 0.0);
        c.put("Sell_final", 0.0);
        c.put("Short_final", 0.0);
        c.put("Cover_final", 0.0);
        return c;
    }

    @Test
    void matchRulesHandleNaNAndTolerance() {
        assertTrue(ColumnDiff.matches(Double.NaN, Double.NaN, 0.05));
        assertFalse(ColumnDiff.matches(Double.NaN, 1.0, 0.05));
        assertFalse(ColumnDiff.matches(1.0, Double.NaN, 0.05));
        assertTrue(ColumnDiff.matches(100.0, 100.02, 0.05));
        assertFalse(ColumnDiff.matches(100.0, 100.2, 0.05));
    }

    @Test
    void alignedBarHasNoDiffs() {
        assertTrue(ColumnDiff.diffBar(clean(), matchingCols()).isEmpty());
    }

    @Test
    void flippedRegimeShowsAsTheDivergingField() {
        Map<String, Double> cols = matchingCols();
        cols.put("istate", 1.0);

        List<ColumnDiff.FieldDiff> diffs = ColumnDiff.diffBar(clean(), cols);

        assertEquals(1, diffs.size());
        assertEquals("istate", diffs.get(0).field());
        assertEquals(-1.0, diffs.get(0).ours());
        assertEquals(1.0, diffs.get(0).ami());
    }

    @Test
    void priceWithinToleranceIsNotADiffButBeyondItIs() {
        Map<String, Double> within = matchingCols();
        within.put("lvwap", 100.4);
        assertTrue(ColumnDiff.diffBar(clean(), within).isEmpty());

        Map<String, Double> beyond = matchingCols();
        beyond.put("lvwap", 101.0);
        assertEquals("lvwap", ColumnDiff.diffBar(clean(), beyond).get(0).field());
    }

    @Test
    void compareExcludesWarmupFromSteadyStateHeadline() {
        List<BarIndicators> ours = List.of(clean(), clean(), clean(), clean());
        Map<String, Double> bad = matchingCols();
        bad.put("istate", 1.0);
        List<AmiBarLogReader.Row> ami = List.of(
                new AmiBarLogReader.Row(1000, matchingCols()),
                new AmiBarLogReader.Row(2000, matchingCols()),
                new AmiBarLogReader.Row(3000, bad),
                new AmiBarLogReader.Row(4000, matchingCols()));

        ColumnDiff.Report afterCut = ColumnDiff.compare(ours, ami, 4);
        assertEquals(2, afterCut.firstAnyBar());
        assertEquals(-1, afterCut.firstSteadyBar());

        ColumnDiff.Report withinWindow = ColumnDiff.compare(ours, ami, 2);
        assertEquals(2, withinWindow.firstSteadyBar());
        assertEquals(1, withinWindow.perField().get("istate").count);
    }
}
