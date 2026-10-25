package com.nqpulse.strategy.breakout;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * Rolls a 1-minute {@link Bar} stream up into fixed-timeframe bars, floored to <b>IST wall-clock</b> buckets.
 * The breakout engine runs one of these per timeframe it needs — the selected base (1/3/5/15-min), 15-min
 * (for the {@code HHV/LLV(4)} band), and hourly (for the {@code ATR(50)} regime) — each fed the SAME 1-min
 * stream, so every timeframe is derived independently from the finest data rather than from the base. That
 * is the operating-periodicity design: switching the base never disturbs the fixed 15-min/hourly references.
 *
 * <p><b>Why IST flooring, not epoch flooring.</b> IST is UTC+5:30, so a plain epoch floor lands the hourly
 * boundary on the half-hour in IST (e.g. 08:30) instead of the top of the hour. Flooring in IST puts hourly
 * buckets on {@code [09:00, 10:00, …]}; the session's first hourly bucket is therefore partial (it holds the
 * 09:15/09:30/09:45 bars) and the rest are full hours — matching how AmiBroker compresses to {@code inHourly}.
 * (For 1/3/5/15-min the two flooring schemes happen to agree, since those divide 30; only hourly differs.)
 *
 * <p>Streaming and stateful: feed 1-min bars in ascending time order. {@link #accept(Bar)} returns the
 * just-completed higher-timeframe bar when the incoming bar opens a new bucket (else {@code null}); call
 * {@link #flush()} once at end of stream for the final partial bucket. A circuit-breaker gap simply means a
 * bucket with no bars is never emitted — bars are stamped by the bucket they fall in, not by a fixed count.
 */
public final class BarAggregator {

    private static final long IST_OFFSET_MS = IstTime.OFFSET_MS;

    private final long bucketMs;
    private final long anchorMs;

    private boolean have;
    private long bucketStartMs;
    private String symbol;
    private double open, high, low, close;
    private long volume;
    private int tickCount;

    public BarAggregator(int tfMinutes) {
        this(tfMinutes, 0);
    }

    /**
     * @param anchorMinutes minutes-past-IST-midnight the buckets are anchored to. 0 = plain wall-clock
     *     (e.g. hourly on {@code [09:00,10:00,…]}). The breakout engine uses {@code 15} for hourly so the
     *     windows are {@code [09:15-10:14], [10:15-11:14], …}} anchored to the 09:15 session open — the
     *     alignment AmiBroker uses (validated in afl-bridge as the {@code :14} hourly boundary).
     */
    public BarAggregator(int tfMinutes, int anchorMinutes) {
        this.bucketMs = tfMinutes * 60_000L;
        this.anchorMs = anchorMinutes * 60_000L;
    }

    /** Copy constructor: duplicates the aggregator's open-bucket state so a preview can run on a throwaway copy. */
    public BarAggregator(BarAggregator other) {
        this.bucketMs = other.bucketMs;
        this.anchorMs = other.anchorMs;
        this.have = other.have;
        this.bucketStartMs = other.bucketStartMs;
        this.symbol = other.symbol;
        this.open = other.open;
        this.high = other.high;
        this.low = other.low;
        this.close = other.close;
        this.volume = other.volume;
        this.tickCount = other.tickCount;
    }

    /** Accumulates one 1-min bar; returns the just-completed bar if this one opens a new bucket, else null. */
    public Bar accept(Bar oneMin) {
        return fold(oneMin.symbol(), oneMin.windowStart(), oneMin.open(), oneMin.high(), oneMin.low(),
                oneMin.close(), oneMin.volume(), oneMin.tickCount());
    }

    /**
     * Accumulates one traded tick as a degenerate one-point bar ({@code open = high = low = close = price},
     * one tick, its own volume) without building a {@link Bar} for it — the per-tick path of the live feed and
     * the tick replay. Returns the just-completed bar if the tick opens a new bucket, else null.
     */
    public Bar accept(String tickSymbol, long timeMillis, double price, long tickVolume) {
        return fold(tickSymbol, timeMillis, price, price, price, price, tickVolume, 1);
    }

    private Bar fold(String sym, long timeMillis, double o, double h, double l, double c, long vol, int ticks) {
        long start = bucketStart(timeMillis);
        Bar completed = null;
        if (have && start != bucketStartMs) {
            completed = current();
            have = false;
        }
        if (!have) {
            have = true;
            bucketStartMs = start;
            symbol = sym;
            open = o;
            high = h;
            low = l;
            close = c;
            volume = vol;
            tickCount = ticks;
        } else {
            high = Math.max(high, h);
            low = Math.min(low, l);
            close = c;
            volume += vol;
            tickCount += ticks;
        }
        return completed;
    }

    /** Emits the final partial bucket, or {@code null} if nothing has been accumulated. */
    public Bar flush() {
        if (!have) {
            return null;
        }
        Bar last = current();
        have = false;
        return last;
    }

    /**
     * The current still-forming bar — everything folded into the open bucket so far — or {@code null} if no
     * bar has started. Unlike {@link #accept}, this does not advance or close anything; it is a read-only
     * snapshot for streaming a bar that grows tick-by-tick before it closes.
     */
    public Bar forming() {
        return have ? current() : null;
    }

    /** Start (epoch millis) of the IST wall-clock bucket the timestamp falls in. Package-private for testing. */
    long bucketStart(long epochMs) {
        long istMs = epochMs + IST_OFFSET_MS;
        long flooredIst = ((istMs - anchorMs) / bucketMs) * bucketMs + anchorMs;
        return flooredIst - IST_OFFSET_MS;
    }

    private Bar current() {
        return new Bar(symbol, bucketStartMs, bucketStartMs + bucketMs,
                open, high, low, close, volume, tickCount);
    }
}
