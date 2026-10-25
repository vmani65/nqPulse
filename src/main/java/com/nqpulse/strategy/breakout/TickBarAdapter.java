package com.nqpulse.strategy.breakout;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.live.Tick;

/**
 * Feeds a live {@link Tick} stream into a {@link BarAggregator} by treating each tick as a degenerate
 * one-point bar: {@code open = high = low = close = ltp}. This is the live-side seam of the bar pipeline —
 * in backtest the aggregator is fed 1-min {@link Bar}s from the DB; live, it is fed ticks through this
 * adapter — so backtest and live build bars with the SAME aggregator and the SAME downstream code path
 * (Principle 1). OHLC aggregation composes, so ticks&rarr;base bars here are identical to ticks&rarr;1-min&rarr;base.
 *
 * <p>The tick's timestamp ({@code receivedAtMillis}) places it in a bucket; its {@code ltp} is the price.
 * Its {@code open/high/low} (the quote's day OHLC) and {@code close} (previous close) are intentionally
 * ignored — only the traded price matters for intrabar bars.
 *
 * <p><b>Volume.</b> This adapter sums each tick's {@code volume} as a per-tick increment. Both sources
 * supply exactly that: the historical tick CSV's per-row volume, and the live AccelPix push stream's
 * per-trade {@code qty} (the retired REST quote poll reported a cumulative day total, which is why an
 * upstream normaliser was once planned — no longer needed). Volume feeds VWAP, so this is the one
 * live-data detail that must stay consistent across sources.
 *
 * <p>Streaming and stateful, exactly like {@link BarAggregator}: {@link #accept(Tick)} returns the
 * just-completed bar when a tick opens a new bucket (else {@code null}); {@link #flush()} emits the tail.
 */
public final class TickBarAdapter {

    private final BarAggregator aggregator;

    public TickBarAdapter(int tfMinutes) {
        this.aggregator = new BarAggregator(tfMinutes);
    }

    /** Folds one tick into the forming bar; returns the just-completed bar if this tick opens a new bucket. */
    public Bar accept(Tick tick) {
        Bar sample = new Bar(
                tick.symbol(),
                tick.receivedAtMillis(),
                tick.receivedAtMillis() + 1,
                tick.ltp(), tick.ltp(), tick.ltp(), tick.ltp(),
                tick.volume(),
                1);
        return aggregator.accept(sample);
    }

    /**
     * Folds one historical 1-min bar into the SAME aggregator the ticks feed, so live warm-up (1-min history)
     * and the live tick stream build one continuous bar series; returns the just-completed bar or {@code null}.
     */
    public Bar accept(Bar oneMin) {
        return aggregator.accept(oneMin);
    }

    /** Emits the final partial bar at end of stream, or {@code null} if no ticks were seen. */
    public Bar flush() {
        return aggregator.flush();
    }

    /** The current still-forming bar after the ticks seen so far, or {@code null} if none — for live streaming. */
    public Bar forming() {
        return aggregator.forming();
    }
}
