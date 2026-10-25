package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SignalChainTest {

    private static final double TOL = 1e-9;

    // One bar with the fixed test context (atr14=5, mid-session so avoidOpen=false, not a new day).
    private static SignalChain.Result step(SignalChain chain,
            double open, double high, double low, double close, double upper, double lower) {
        return chain.process(open, high, low, close, upper, lower, 5.0, false, false);
    }

    @Test
    void startsInTheShortRegimeWithNoSignalsOrLevels() {
        SignalChain chain = new SignalChain();
        SignalChain.Result r = step(chain, 100, 100, 100, 100, 110, 90);

        assertTrue(r.iShortPos());
        assertFalse(r.iBuyPos());
        assertTrue(Double.isNaN(r.iBuy2High()));
        assertTrue(Double.isNaN(r.iShort2Low()));
        assertFalse(r.buy());
        assertFalse(r.shortSignal());
    }

    @Test
    void closeCrossingUpperFlipsLongFreezesTheLevelThenABreakoutBuys() {
        SignalChain chain = new SignalChain();
        SignalChain.Result b1 = step(chain, 100, 100, 95, 100, 110, 90);
        SignalChain.Result b2 = step(chain, 112, 120, 112, 115, 110, 90);
        SignalChain.Result b3 = step(chain, 121, 125, 121, 121, 110, 90);

        assertTrue(b1.iShortPos());
        assertTrue(b2.iBuyPos());
        assertEquals(120.0, b2.iBuy2High(), TOL);
        assertFalse(b2.buy());
        assertTrue(b3.buy());
    }

    @Test
    void exRemSuppressesARepeatBuyWithNoInterveningExit() {
        SignalChain chain = new SignalChain();
        step(chain, 100, 100, 95, 100, 110, 90);
        step(chain, 112, 120, 112, 115, 110, 90);
        SignalChain.Result breakout = step(chain, 121, 125, 121, 121, 110, 90);
        SignalChain.Result again = step(chain, 126, 130, 126, 128, 110, 90);

        assertTrue(breakout.buy());
        assertFalse(again.buy());
    }

    @Test
    void stopLongFiresASellWhenPriceFallsAnAtrBelowTheEntry() {
        SignalChain chain = new SignalChain();
        step(chain, 100, 100, 95, 100, 110, 90);
        step(chain, 112, 120, 112, 115, 110, 90);
        step(chain, 121, 125, 121, 121, 110, 90);
        SignalChain.Result stopped = step(chain, 116, 116, 114, 114, 110, 90);

        assertTrue(stopped.stopLong());
        assertTrue(stopped.sell());
    }

    @Test
    void lowCrossingBelowFlipsShortFreezesTheLevelThenABreakdownShorts() {
        SignalChain chain = new SignalChain();
        step(chain, 100, 100, 100, 100, 110, 90);
        step(chain, 112, 120, 112, 115, 110, 90);
        SignalChain.Result flip = step(chain, 110, 112, 85, 80, 110, 90);
        SignalChain.Result breakdown = step(chain, 84, 88, 80, 82, 110, 90);

        assertTrue(flip.iShortPos());
        assertEquals(85.0, flip.iShort2Low(), TOL);
        assertFalse(flip.shortSignal());
        assertTrue(breakdown.shortSignal());
    }
}
