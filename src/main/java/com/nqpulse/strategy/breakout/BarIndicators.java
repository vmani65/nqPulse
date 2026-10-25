package com.nqpulse.strategy.breakout;

/**
 * Per-bar Layer-1 output of {@link BreakoutEngine}: the breakout.afl indicator values for one operating-
 * timeframe bar, in the order the AFL computes them. This is the object Layer-1 is validated against the
 * AmiBroker export field-by-field, and that the signal stage (and chart) will read.
 *
 * <p>Slices 3a/3b/3c fill the indicator set (intraday base fields, hourly regime, 15-min volatility and
 * bands); Slice 4 appends the signal stage — regime ({@code iBuyPos}/{@code iShortPos}), the frozen breakout
 * levels ({@code iBuy2High}/{@code iShort2Low}), the raw stops, and the de-duplicated Buy/Sell/Short/Cover
 * signals. This is the full per-bar object the AmiBroker diff (Slice 5) and Layer 2 (fills) consume.
 *
 * <p>{@code timeSeconds} is the bar's start in epoch seconds (chart units). NaN marks an AFL-null value —
 * an indicator that does not yet have enough history (e.g. {@code atr14} before 14 bars, {@code yVwap}
 * before the first day rolls over, {@code iPRBATR}/{@code lvwap} before their windows fill). {@code istate}
 * defaults to {@code -1} and {@code len} to the longest length while the hourly regime is still warming up,
 * matching the AFL's null handling.
 */
public record BarIndicators(
        long timeSeconds,
        double open,
        double high,
        double low,
        double close,
        long volume,
        boolean newDay,
        boolean newMonth,
        int barsSoFarToday,
        long startBar,
        double vwap,
        double yVwap,
        double atrIntraday,
        double atr14,
        double hourlyAtr,
        double hourlyLr,
        int istate,
        double iPRBATR,
        int len,
        double lvwap,
        double hHour,
        double lHour,
        double pctHour,
        double upper,
        double lower,
        boolean iBuy,
        boolean iBuy2,
        boolean iShort2,
        boolean iBuyPos,
        boolean iShortPos,
        double iBuy2High,
        double iShort2Low,
        boolean stopLong,
        boolean stopShort,
        boolean buy,
        boolean sell,
        boolean shortSignal,
        boolean cover
) {
}
