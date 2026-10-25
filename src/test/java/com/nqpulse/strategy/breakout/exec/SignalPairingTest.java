package com.nqpulse.strategy.breakout.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.strategy.breakout.BarIndicators;

class SignalPairingTest {

    private static BarIndicators bar(long sec, double iBuy2High, double iShort2Low,
            boolean buy, boolean sell, boolean shortSig, boolean cover) {
        return new BarIndicators(
                sec,
                0.0, 0.0, 0.0, 0.0,
                0L,
                false, false,
                0,
                0L,
                0.0, 0.0, 0.0, 0.0,
                0.0, 0.0,
                0,
                0.0,
                0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                false, false, false,
                false, false,
                iBuy2High, iShort2Low,
                false, false,
                buy, sell, shortSig, cover);
    }

    @Test
    void reversalsCloseAndReopenAtTheSameLevel() {
        SignalPairing p = new SignalPairing();
        p.onBar(bar(100, 5000, 4900, true, false, false, false));
        p.onBar(bar(200, 5000, 4900, false, true, true, false));
        p.onBar(bar(300, 5100, 4900, true, false, false, true));

        List<SignalPairing.Round> t = p.trades();
        assertEquals(2, t.size());
        assertEquals(true, t.get(0).isLong());
        assertEquals(5000.0, t.get(0).entryPrice());
        assertEquals(4900.0, t.get(0).exitPrice(), "long exits at the short reversal level");
        assertEquals(false, t.get(1).isLong());
        assertEquals(4900.0, t.get(1).entryPrice(), "short opens at the same level the long closed");
        assertEquals(5100.0, t.get(1).exitPrice(), "short covers at the buy reversal level");
    }

    @Test
    void pureStopExitUsesTheMostRecentHeldShortLevel() {
        SignalPairing p = new SignalPairing();
        p.onBar(bar(100, 5000, 4800, false, false, true, false));
        p.onBar(bar(200, 5000, 4800, false, false, false, true));
        p.onBar(bar(300, 5000, 4800, true, false, false, false));
        p.onBar(bar(400, 5000, 4800, false, true, false, false));

        List<SignalPairing.Round> t = p.trades();
        assertEquals(2, t.size());
        assertEquals(false, t.get(0).isLong());
        assertEquals(true, t.get(1).isLong());
        assertEquals(5000.0, t.get(1).entryPrice());
        assertEquals(4800.0, t.get(1).exitPrice(), "stop exit prices at the held short level (ValueWhen Short)");
    }
}
