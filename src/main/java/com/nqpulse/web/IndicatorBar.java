package com.nqpulse.web;

/**
 * Per-bar indicator values for the chart overlays: VWAP and the breakout bands, plus (live mode) the two
 * frozen breakout levels the resting orders sit at — {@code buyLevel} = iBuy2High, {@code shortLevel} =
 * iShort2Low. A value is {@code null} where the indicator has no point yet (warm-up) or the mode does not
 * send it; the chart simply leaves that line empty there.
 */
public record IndicatorBar(
        long time,
        Double vwap,
        Double upper,
        Double lower,
        Double buyLevel,
        Double shortLevel
) {

    public IndicatorBar(long time, Double vwap, Double upper, Double lower) {
        this(time, vwap, upper, lower, null, null);
    }
}
