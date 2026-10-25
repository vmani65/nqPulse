package com.nqpulse.strategy.breakout.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.strategy.breakout.BreakoutEngine;

/**
 * Structural guarantees of the optimizer's bar-driven replay: it produces round-trip trades on a stream that
 * genuinely trades, every intraday continuous-cross fill lands exactly ON its trigger level (the owner's
 * zero-slippage level-fill accounting — REVERSE exits at the reverse level, and only session gaps may fill
 * away from the level), and the walk is deterministic (same bars → identical ledger).
 */
class BarLevelReplayTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static List<Bar> stream() {
        List<Bar> bars = new ArrayList<>();
        ZonedDateTime day = ZonedDateTime.of(2024, 1, 1, 9, 15, 0, 0, IST);
        int i = 0;
        for (int d = 0; d < 40; d++) {
            for (int s = 0; s < 25; s++) {
                long start = day.plusDays(d).plusMinutes(15L * s).toInstant().toEpochMilli();
                double mid = 1000 + 60 * Math.sin(i * 0.21) + 25 * Math.sin(i * 0.047) + (i % 13);
                double open = mid - 2 + (i % 5);
                double close = mid + 3 - (i % 7);
                double high = Math.max(open, close) + 4;
                double low = Math.min(open, close) - 4;
                bars.add(new Bar("NIFTY", start, start + 900_000, open, high, low, close, 1000 + (i % 90) * 10, 1));
                i++;
            }
        }
        return bars;
    }

    @Test
    void tradesFillAtTheirLevelsAndTheWalkIsDeterministic() {
        List<Bar> bars = stream();
        List<Trade> first = BarLevelReplay.run(bars, new BreakoutEngine(), 1.0);
        List<Trade> second = BarLevelReplay.run(bars, new BreakoutEngine(), 1.0);

        assertTrue(first.size() > 3, "the stream must actually trade");
        assertEquals(first, second, "identical bars must produce the identical ledger");

        int intradayEntries = 0;
        for (Trade t : first) {
            if (!isDayOpenTick(t.entryMillis())) {
                assertEquals(t.entryLevel(), t.entryPrice(), 1e-9,
                        "intraday continuous-cross entries fill exactly at the level");
                intradayEntries++;
            }
            if (t.reason() == Trade.ExitReason.REVERSE && !isDayOpenTick(t.exitMillis())) {
                assertEquals(t.exitLevel(), t.exitPrice(), 1e-9,
                        "intraday reverse exits fill exactly at the reverse level");
            }
        }
        assertTrue(intradayEntries > 0);
    }

    /** True when the fill happened on the first path point of the day's first bar (the session-gap tick). */
    private static boolean isDayOpenTick(long millis) {
        ZonedDateTime t = java.time.Instant.ofEpochMilli(millis).atZone(IST);
        return t.getHour() == 9 && t.getMinute() == 15 && t.getSecond() == 0 && t.getNano() == 0;
    }
}
