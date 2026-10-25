package com.nqpulse.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ModeRouteControllerTest {

    @Test
    void rootRedirectsToTheActiveMode() {
        assertEquals("redirect:/backtest", new ModeRouteController("backtest").root());
        assertEquals("redirect:/live", new ModeRouteController("live").root());
    }

    @Test
    void activeModePathServesTheUiAndTheOtherModePathRedirects() {
        ModeRouteController backtest = new ModeRouteController("backtest");
        assertEquals("forward:/index.html", backtest.route("backtest"));
        assertEquals("redirect:/backtest", backtest.route("live"));

        ModeRouteController live = new ModeRouteController("live");
        assertEquals("forward:/index.html", live.route("live"));
        assertEquals("redirect:/live", live.route("backtest"));
    }

    @Test
    void analysisModesAndMissingModeFallBackToTheBacktestUi() {
        assertEquals("backtest", ModeRouteController.uiModeFor("diff"));
        assertEquals("backtest", ModeRouteController.uiModeFor("ledger"));
        assertEquals("backtest", ModeRouteController.uiModeFor(""));
        assertEquals("live", ModeRouteController.uiModeFor("LIVE"));
    }
}
