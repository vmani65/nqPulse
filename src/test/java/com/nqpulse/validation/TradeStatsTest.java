package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.exec.SignalPairing;

class TradeStatsTest {

    private static SignalPairing.Round round(boolean isLong, long entrySec, double entry, double exit) {
        return new SignalPairing.Round(isLong, entrySec, entry, entrySec + 60, exit);
    }

    @Test
    void scoresOnlyTradesInsideTheWindowAndAppliesTheCostHaircut() {
        List<SignalPairing.Round> rounds = List.of(
                round(true, 100, 1000, 1030),
                round(false, 200, 1050, 1030),
                round(true, 999, 1000, 2000),
                round(true, 150, Double.NaN, 1030));

        TradeStats s = TradeStats.of(rounds, 0, 500, 5.0);

        assertEquals(2, s.trades(), "outside-window and NaN trades are excluded");
        assertEquals(30 - 5 + 20 - 5, s.netPoints(), 1e-9);
        assertEquals(100.0, s.winPct(), 1e-9);
        assertEquals(0.0, s.maxDrawdown(), 1e-9);
    }

    @Test
    void drawdownIsTheDeepestPeakToTroughOfTheEquityCurve() {
        List<SignalPairing.Round> rounds = List.of(
                round(true, 1, 1000, 1100),
                round(true, 2, 1000, 940),
                round(true, 3, 1000, 960),
                round(true, 4, 1000, 1200));

        TradeStats s = TradeStats.of(rounds, 0, 100, 0.0);

        assertEquals(4, s.trades());
        assertEquals(100 - 60 - 40 + 200, s.netPoints(), 1e-9);
        assertEquals(100.0, s.maxDrawdown(), 1e-9, "peak +100 → trough 0 after two losers");
        assertEquals(s.netPoints() / 100.0, s.netOverDd(), 1e-9);
    }
}
