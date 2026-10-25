package com.nqpulse.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.nqpulse.monitor.LivenessMonitor.Status;

class LivenessMonitorTest {

    private static final long NOW = 1_000_000L;

    @Test
    void startingWhenNothingHasArrivedYet() {
        assertEquals(Status.STARTING, LivenessMonitor.evaluate(NOW, 0, 0, 0, true));
    }

    @Test
    void connectionDeadWhenNoServerMessageForThreeKeepAlivesEvenOffHours() {
        assertEquals(Status.CONNECTION_DEAD, LivenessMonitor.evaluate(NOW, NOW - 60_000, NOW, NOW, false));
    }

    @Test
    void connectionAliveWhileKeepAlivesAreWithinTheWindow() {
        assertEquals(Status.MARKET_CLOSED, LivenessMonitor.evaluate(NOW, NOW - 20_000, 0, 0, false));
    }

    @Test
    void marketClosedIsHealthyEvenWithNoTicks() {
        assertEquals(Status.MARKET_CLOSED, LivenessMonitor.evaluate(NOW, NOW - 100, 0, 0, false));
    }

    @Test
    void feedStalledWhenNoTicksDuringMarketHours() {
        assertEquals(Status.FEED_STALLED, LivenessMonitor.evaluate(NOW, NOW - 100, NOW - 20_000, NOW, true));
    }

    @Test
    void strategyHungWhenTicksArriveButNoneProcessed() {
        assertEquals(Status.STRATEGY_HUNG, LivenessMonitor.evaluate(NOW, NOW - 100, NOW - 100, NOW - 20_000, true));
    }

    @Test
    void healthyWhenAllThreeAreFreshDuringMarketHours() {
        assertEquals(Status.HEALTHY, LivenessMonitor.evaluate(NOW, NOW - 100, NOW - 100, NOW - 100, true));
    }
}
