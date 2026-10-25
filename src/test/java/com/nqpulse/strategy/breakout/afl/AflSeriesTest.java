package com.nqpulse.strategy.breakout.afl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AflSeriesTest {

    private static final double TOL = 1e-9;

    @Test
    void refReturnsTheValueOneBarBackAndNullOnTheFirstBar() {
        AflSeries.Ref<Double> ref = new AflSeries.Ref<>();
        assertNull(ref.update(1.0));
        assertEquals(1.0, ref.update(2.0));
        assertEquals(2.0, ref.update(3.0));
    }

    @Test
    void refWorksForNonNumericTypes() {
        AflSeries.Ref<Boolean> ref = new AflSeries.Ref<>();
        assertNull(ref.update(true));
        assertEquals(true, ref.update(false));
    }

    @Test
    void refBoolIsFalseOnTheFirstBarThenOneBarBack() {
        AflSeries.RefBool ref = new AflSeries.RefBool();
        assertFalse(ref.update(true));
        assertTrue(ref.update(false));
        assertFalse(ref.update(true));
        AflSeries.RefBool copy = new AflSeries.RefBool(ref);
        assertTrue(copy.update(false));
        assertTrue(ref.update(false));
    }

    @Test
    void barsSinceIsZeroOnATrueBarAndCountsUpOtherwise() {
        AflSeries.BarsSince bs = new AflSeries.BarsSince();
        assertEquals(0L, bs.update(false));
        assertEquals(1L, bs.update(false));
        assertEquals(0L, bs.update(true));
        assertEquals(1L, bs.update(false));
        assertEquals(2L, bs.update(false));
    }

    @Test
    void barsSinceIsZeroWhenTrueOnTheFirstBar() {
        AflSeries.BarsSince bs = new AflSeries.BarsSince();
        assertEquals(0L, bs.update(true));
    }

    @Test
    void crossFiresOnlyWhenAMovesAboveBAndNeverOnTheFirstBar() {
        AflSeries.Cross cross = new AflSeries.Cross();
        assertFalse(cross.update(5.0, 1.0));
        cross = new AflSeries.Cross();
        cross.update(1.0, 2.0);
        assertTrue(cross.update(3.0, 2.0));
        assertFalse(cross.update(4.0, 2.0));
    }

    @Test
    void crossTreatsEqualThenAboveAsACross() {
        AflSeries.Cross cross = new AflSeries.Cross();
        cross.update(2.0, 2.0);
        assertFalse(cross.update(2.0, 2.0));
        assertTrue(cross.update(3.0, 2.0));
    }

    @Test
    void flipLatchesOnAtSetAndOffAtReset() {
        AflSeries.Flip flip = new AflSeries.Flip();
        assertFalse(flip.update(false, false));
        assertTrue(flip.update(true, false));
        assertTrue(flip.update(false, false));
        assertFalse(flip.update(false, true));
    }

    @Test
    void flipSetWinsWhenSetAndResetCoincide() {
        AflSeries.Flip flip = new AflSeries.Flip();
        assertTrue(flip.update(true, true));
    }

    @Test
    void exRemPassesFirstSignalThenSuppressesUntilReset() {
        AflSeries.ExRem exRem = new AflSeries.ExRem();
        assertTrue(exRem.update(true, false));
        assertFalse(exRem.update(true, false));
        assertFalse(exRem.update(false, true));
        assertTrue(exRem.update(true, false));
    }

    @Test
    void exRemSameBarSignalAndResetFiresThenReArms() {
        AflSeries.ExRem exRem = new AflSeries.ExRem();
        assertTrue(exRem.update(true, true));
        assertTrue(exRem.update(true, false));
    }

    @Test
    void valueWhenIsNaNBeforeFirstTrueThenCapturesAndHolds() {
        AflSeries.ValueWhen vw = new AflSeries.ValueWhen();
        assertTrue(Double.isNaN(vw.update(false, 5.0)));
        assertEquals(10.0, vw.update(true, 10.0), TOL);
        assertEquals(10.0, vw.update(false, 99.0), TOL);
        assertEquals(20.0, vw.update(true, 20.0), TOL);
    }
}
