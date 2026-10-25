package com.nqpulse.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.exec.Trade;
import com.nqpulse.strategy.breakout.exec.Trade.ExitReason;

class TradeReconciliationTest {

    private static Trade ourTrade(boolean isLong, long entrySec, long exitSec, double entry, double exit,
            ExitReason reason) {
        return new Trade(isLong, entrySec * 1000, entry, entry, exitSec * 1000, exit, exit, reason);
    }

    @Test
    void matchesBySideAndEntryBarWithinTolerance() {
        List<AmiTrade> ref = List.of(new AmiTrade(true, 1000, 100.0, 2000, 110.0));
        List<Trade> ours = List.of(ourTrade(true, 1300, 2000, 101.0, 109.0, ExitReason.REVERSE));

        assertEquals(1, TradeReconciliation.reconcile(ref, ours, 900, 900).matched());
        assertEquals(0, TradeReconciliation.reconcile(ref, ours, 200, 900).matched(), "outside the entry tolerance");
    }

    @Test
    void sideMustAgreeToMatch() {
        List<AmiTrade> ref = List.of(new AmiTrade(true, 1000, 100.0, 2000, 110.0));
        List<Trade> ours = List.of(ourTrade(false, 1000, 2000, 100.0, 95.0, ExitReason.REVERSE));

        assertEquals(0, TradeReconciliation.reconcile(ref, ours, 900, 900).matched());
    }

    @Test
    void sameTradeSubsetMeasuresRealSlippageWhenBothLegsAlign() {
        List<AmiTrade> ref = List.of(
                new AmiTrade(true, 1000, 100.0, 2000, 90.0),
                new AmiTrade(true, 5000, 200.0, 6000, 190.0));
        List<Trade> ours = List.of(
                ourTrade(true, 1000, 2000, 100.0, 96.0, ExitReason.STOP),
                ourTrade(true, 5000, 6000, 200.0, 189.0, ExitReason.REVERSE));

        TradeReconciliation.Report r = TradeReconciliation.reconcile(ref, ours, 900, 900);

        assertEquals(2, r.matched());
        assertEquals(2, r.cleanCount(), "both pairs align on entry and exit");
        assertEquals(0, r.divergentCount());
        assertEquals(3.5, r.cleanMedianAbsExitDiff(), 1e-9);
        assertEquals(-20.0, r.cleanAmiPoints(), 1e-9);
        assertEquals(-15.0, r.cleanOurPoints(), 1e-9);
        assertEquals(-15.0, r.cleanOurIdealizedPoints(), 1e-9, "levels equal prices here, so idealized = real");
        assertEquals(2, r.rows().size());
    }

    @Test
    void exitNotAligningIsClassifiedPathDivergentNotSlippage() {
        List<AmiTrade> ref = List.of(new AmiTrade(true, 1000, 100.0, 2000, 130.0));
        List<Trade> ours = List.of(ourTrade(true, 1000, 9000, 100.0, 95.0, ExitReason.STOP));

        TradeReconciliation.Report r = TradeReconciliation.reconcile(ref, ours, 900, 900);

        assertEquals(1, r.matched());
        assertEquals(0, r.cleanCount(), "exit times 2000 vs 9000 are far apart → different exit event");
        assertEquals(1, r.divergentCount());
        assertEquals(false, r.rows().get(0).exitAligned());
    }
}
