package com.nqpulse.strategy.backtest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.execution.SignalListener;
import com.nqpulse.web.CandleUpdate;

class BacktestReplayTest {

    @Test
    void processBarRunsTheEngineAndMapsToTheCandleInSeconds() {
        BacktestReplay replay = new BacktestReplay(null, new SignalListener(), null);

        CandleUpdate first = replay.processBar(bar(1_000_000L, 100.0));
        assertEquals(1000L, first.time());
        assertEquals(100.0, first.close());

        CandleUpdate second = replay.processBar(bar(1_060_000L, 120.0));
        assertEquals(120.0, second.close());
        assertNull(second.signal());
    }

    @Test
    void clampsDelayIntoRange() {
        assertEquals(0L, BacktestReplay.clampDelay(-5));
        assertEquals(50L, BacktestReplay.clampDelay(50));
        assertEquals(2_000L, BacktestReplay.clampDelay(999_999));
    }

    @Test
    void clampsMaxBarsIntoRange() {
        assertEquals(1L, BacktestReplay.clampMaxBars(0));
        assertEquals(1_500L, BacktestReplay.clampMaxBars(1_500));
        assertEquals(2_000_000L, BacktestReplay.clampMaxBars(999_999_999));
    }

    @Test
    void clampsTimeframeToSupportedValues() {
        assertEquals(1, BacktestReplay.clampTf(1));
        assertEquals(5, BacktestReplay.clampTf(5));
        assertEquals(15, BacktestReplay.clampTf(15));
        assertEquals(1, BacktestReplay.clampTf(7));
    }

    @Test
    void downsampleKeepsEverythingUnderTheCap() {
        List<CandleUpdate> bars = List.of(candle(1, null), candle(2, null), candle(3, null));
        assertEquals(3, BacktestReplay.downsample(bars, 5).size());
    }

    @Test
    void downsampleShrinksLargeBatchesButKeepsSignalsAndLastBar() {
        List<CandleUpdate> bars = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            bars.add(candle(i, i == 17 ? "BUY" : null));
        }

        List<CandleUpdate> out = BacktestReplay.downsample(bars, 10);

        assertTrue(out.size() < bars.size());
        assertTrue(out.stream().anyMatch(c -> "BUY".equals(c.signal())));
        assertEquals(99L, out.get(out.size() - 1).time());
    }

    private static Bar bar(long windowStart, double close) {
        return new Bar("NIFTY", windowStart, windowStart + 60_000, close, close, close, close, 0L, 0);
    }

    private static CandleUpdate candle(long time, String signal) {
        return new CandleUpdate(time, 1.0, 1.0, 1.0, 1.0, signal);
    }
}
