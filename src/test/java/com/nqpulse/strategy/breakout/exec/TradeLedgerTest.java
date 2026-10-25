package com.nqpulse.strategy.breakout.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.exec.Trade.ExitReason;

class TradeLedgerTest {

    private static Trade trade(boolean isLong, double entry, double exit, ExitReason reason) {
        return new Trade(isLong, 1, entry, entry, 2, exit, exit, reason);
    }

    @Test
    void pointsAreSignedSoProfitIsPositiveForBothSides() {
        assertEquals(10.0, TradeLedger.points(trade(true, 100, 110, ExitReason.REVERSE)));
        assertEquals(5.0, TradeLedger.points(trade(false, 100, 95, ExitReason.REVERSE)));
        assertEquals(-2.0, TradeLedger.points(trade(true, 100, 98, ExitReason.STOP)));
    }

    @Test
    void idealizedPointsUseTheTriggerLevelsAndExposeSlippage() {
        Trade longStop = new Trade(true, 1, 100.0, 100.0, 2, 94.0, 95.0, ExitReason.STOP);

        assertEquals(-6.0, TradeLedger.points(longStop), 1e-9, "real fill exited at 94");
        assertEquals(-5.0, TradeLedger.idealizedPoints(longStop), 1e-9, "level fill would exit at the 95 stop");
    }

    @Test
    void summaryReportsRealizedIdealizedAndCounts() {
        TradeLedger ledger = new TradeLedger();
        ledger.add(trade(true, 100, 110, ExitReason.REVERSE));
        ledger.add(trade(false, 100, 95, ExitReason.REVERSE));
        ledger.add(new Trade(true, 5, 100.0, 100.0, 6, 98.0, 99.0, ExitReason.STOP));

        TradeLedger.Summary s = ledger.summary();

        assertEquals(3, s.total());
        assertEquals(2, s.longs());
        assertEquals(1, s.shorts());
        assertEquals(1, s.stops());
        assertEquals(2, s.reverses());
        assertEquals(13.0, s.totalPoints(), 1e-9, "real fills: +10 +5 -2");
        assertEquals(14.0, s.idealizedPoints(), 1e-9, "level fills: +10 +5 -1");
        assertEquals(2, s.wins());
    }
}
