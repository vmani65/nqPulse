package com.nqpulse.strategy.backtest;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * Rolls the 1-minute {@link Bar} stream into operating-timeframe bars — the bars the strategy actually
 * decides on. This is the pre-engine seam that makes the timeframe selector a real "periodicity" knob
 * (AmiBroker-style) instead of a display-only zoom: feed the engine 15-min bars and it computes ATR(1),
 * VWAP and the crossovers on 15-min bars, so signals fire ~15x less often.
 *
 * <p>Buckets are epoch-floored to {@code tfMinutes}; for 5m/15m those boundaries coincide with the 09:15
 * IST market-open anchoring used by {@link com.nqpulse.web.TimeframeAggregator}, so the operating bars and
 * the chart line up. {@code tfMinutes == 1} is the identity case (each 1-min bar is its own bucket).
 *
 * <p>Streaming and stateful: feed 1-min bars in ascending time order; {@link #accept(Bar)} returns the
 * just-completed operating bar when the incoming bar opens a new bucket (else null). Call {@link #flush()}
 * once at end of stream to emit the final partial bucket. Empty buckets (circuit-breaker gaps) are simply
 * never emitted, matching reality.
 */
public final class OperatingBarAggregator {

    private final long bucketMs;

    private boolean have;
    private long    winStart;
    private String  symbol;
    private double  open, high, low, close;
    private long    volume;
    private int     tickCount;

    public OperatingBarAggregator(int tfMinutes) {
        this.bucketMs = tfMinutes * 60_000L;
    }

    /** Accumulates one 1-min bar; returns the just-completed operating bar if this bar opens a new bucket. */
    public Bar accept(Bar oneMin) {
        long b = (oneMin.windowStart() / bucketMs) * bucketMs;
        Bar completed = null;
        if (have && b != winStart) {
            completed = current();
            have = false;
        }
        if (!have) {
            have = true;
            winStart = b;
            symbol = oneMin.symbol();
            open = oneMin.open();
            high = oneMin.high();
            low = oneMin.low();
            close = oneMin.close();
            volume = oneMin.volume();
            tickCount = oneMin.tickCount();
        } else {
            high = Math.max(high, oneMin.high());
            low = Math.min(low, oneMin.low());
            close = oneMin.close();
            volume += oneMin.volume();
            tickCount += oneMin.tickCount();
        }
        return completed;
    }

    /** Emits the final partial bucket (or null if nothing has been accumulated). */
    public Bar flush() {
        if (!have) {
            return null;
        }
        Bar last = current();
        have = false;
        return last;
    }

    private Bar current() {
        return new Bar(symbol, winStart, winStart + bucketMs, open, high, low, close, volume, tickCount);
    }
}
