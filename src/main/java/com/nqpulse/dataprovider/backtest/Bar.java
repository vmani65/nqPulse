package com.nqpulse.dataprovider.backtest;

/**
 * One 1-minute OHLC bar, a faithful mirror of a row in the SQLite {@code candles}
 * table (the same source afl-bridge reads). {@code windowStart}/{@code windowEnd}
 * are Unix epoch millis at the 1-minute boundary.
 *
 * <p>This is what the backtest reads and passes along today. Later we may turn each
 * bar into a stream of synthesized sub-minute ticks; that is deliberately not built
 * yet (nqPulse Idea Doc, Section 11).
 */
public record Bar(
        String symbol,
        long windowStart,
        long windowEnd,
        double open,
        double high,
        double low,
        double close,
        long volume,
        int tickCount
) {
}
