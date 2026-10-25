package com.nqpulse.web;

/**
 * One candle for the chart: {@code time} is epoch SECONDS (Lightweight Charts' unit), OHLC, an optional
 * signal label (BUY/SELL/SHORT/COVER) to draw a marker on the bar, and, in live mode, the strategy's
 * position at that bar (LONG/SHORT/FLAT) so the chart can colour candles by position; the backtest leaves it
 * null and the chart falls back to up/down colouring.
 */
public record CandleUpdate(
        long time,
        double open,
        double high,
        double low,
        double close,
        String signal,
        String position
) {

    public CandleUpdate(long time, double open, double high, double low, double close, String signal) {
        this(time, open, high, low, close, signal, null);
    }
}
