package com.nqpulse.strategy.backtest.swingmaster;

import java.time.Instant;

/**
 * Immutable completed OHLC candle. The timeframeMinutes field is 1 for base candles
 * stored in DB; derived timeframes are built in-memory by TimeframeDeriver.
 */
public record OhlcCandle(
        String symbol,
        Instant windowStart,
        Instant windowEnd,
        double open,
        double high,
        double low,
        double close,
        long volume,
        int tickCount,
        int timeframeMinutes
) {
    /** Convenience: epoch seconds for TradingView (lightweight-charts uses seconds, not millis) */
    public long timeSeconds() {
        return windowStart.getEpochSecond();
    }

    public long windowStartMillis() {
        return windowStart.toEpochMilli();
    }
}
