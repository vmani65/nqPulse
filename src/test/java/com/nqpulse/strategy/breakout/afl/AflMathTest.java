package com.nqpulse.strategy.breakout.afl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Hand-computed checks for the AFL math primitives. Each expected value is worked out by hand in the test
 * name or assertions, so a failure points at the formula, not at a fixture.
 */
class AflMathTest {

    private static final double TOL = 1e-9;

    @Test
    void trueRangeOfFirstBarIsHighMinusLow() {
        assertEquals(2.0, AflMath.trueRange(10.0, 8.0, Double.NaN), TOL);
    }

    @Test
    void trueRangePicksLargestOfThreeRanges() {
        assertEquals(2.0, AflMath.trueRange(11.0, 9.0, 10.0), TOL);
        assertEquals(4.0, AflMath.trueRange(12.0, 10.0, 8.0), TOL);
        assertEquals(5.0, AflMath.trueRange(10.0, 9.0, 14.0), TOL);
    }

    @Test
    void atrSeedsWithSimpleAverageThenSmoothsWilder() {
        double[] high = {10, 11, 12, 13};
        double[] low = {8, 9, 10, 10};
        double[] close = {9, 10, 11, 12};
        double[] atr = AflMath.atr(high, low, close, 3);
        assertTrue(Double.isNaN(atr[0]));
        assertTrue(Double.isNaN(atr[1]));
        assertEquals(2.0, atr[2], TOL);
        assertEquals(7.0 / 3.0, atr[3], TOL);
    }

    @Test
    void atrIsAllNaNWhenFewerBarsThanPeriod() {
        double[] high = {10, 11};
        double[] low = {8, 9};
        double[] close = {9, 10};
        double[] atr = AflMath.atr(high, low, close, 3);
        assertTrue(Double.isNaN(atr[0]));
        assertTrue(Double.isNaN(atr[1]));
    }

    @Test
    void linearRegEndpointFollowsAPerfectLine() {
        assertEquals(5.0, AflMath.linearRegEndpoint(new double[] {1, 2, 3, 4, 5}, 5), TOL);
    }

    @Test
    void linearRegEndpointOfFlatSeriesIsThatLevel() {
        assertEquals(3.0, AflMath.linearRegEndpoint(new double[] {3, 3, 3}, 3), TOL);
    }

    @Test
    void linearRegUsesOnlyTheLastPeriodValues() {
        assertEquals(3.0, AflMath.linearRegEndpoint(new double[] {100, 1, 2, 3}, 3), TOL);
    }

    @Test
    void linearRegOfPeriodOneIsTheValueItself() {
        assertEquals(7.0, AflMath.linearRegEndpoint(new double[] {4, 5, 7}, 1), TOL);
    }

    @Test
    void linearRegIsNaNWithTooFewValuesOrNaNInWindow() {
        assertTrue(Double.isNaN(AflMath.linearRegEndpoint(new double[] {1, 2}, 3)));
        assertTrue(Double.isNaN(AflMath.linearRegEndpoint(new double[] {1, Double.NaN, 3}, 3)));
    }

    @Test
    void percentRankCountsPriorValuesBelowCurrentOverPeriod() {
        assertEquals(100.0, AflMath.percentRank(new double[] {1, 2, 3, 4, 5}, 4), TOL);
        assertEquals(0.0, AflMath.percentRank(new double[] {5, 4, 3, 2, 1}, 4), TOL);
        assertEquals(50.0, AflMath.percentRank(new double[] {1, 2, 3, 4, 3}, 4), TOL);
    }

    @Test
    void percentRankNeedsPeriodPlusOneValues() {
        assertTrue(Double.isNaN(AflMath.percentRank(new double[] {1, 2, 3, 4}, 4)));
    }

    @Test
    void hhvAndLlvOverLastPeriodValues() {
        double[] values = {1, 5, 3, 2};
        assertEquals(5.0, AflMath.hhv(values, 3), TOL);
        assertEquals(2.0, AflMath.llv(values, 3), TOL);
    }

    @Test
    void hhvAndLlvAreNaNWithTooFewValues() {
        assertTrue(Double.isNaN(AflMath.hhv(new double[] {1, 2}, 3)));
        assertTrue(Double.isNaN(AflMath.llv(new double[] {1, 2}, 3)));
    }

    @Test
    void sumOfLastPeriodValues() {
        assertEquals(7.0, AflMath.sum(new double[] {1, 2, 3, 4}, 2), TOL);
    }

    @Test
    void sumIsNaNWithTooFewValues() {
        assertTrue(Double.isNaN(AflMath.sum(new double[] {1}, 2)));
    }
}
