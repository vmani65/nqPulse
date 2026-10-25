package com.nqpulse.strategy.backtest.swingmaster;

import java.util.List;

/**
 * Per-bar output from SwingSignalEngine.
 * Carries all indicator values and any signals that fired on this 1-min candle.
 */
public record SwingBarResult(
        double vwap,
        double lvwap,
        double upper,
        double lower,
        boolean iBuyPos,          // true = bullish regime, false = bearish
        List<SignalType> signals,  // empty, or 1–2 signals (2 on flip bars)
        double entryPrice          // price at which entry fired, or NaN
) {}
