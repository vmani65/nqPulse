package com.nqpulse.dataprovider.backtest;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for the backtest data source, bound from {@code nqpulse.backtest.*}
 * in application.properties (or overridden by the launcher's environment variables in prod).
 * A record, so the values are immutable once the app starts.
 *
 * <p>{@code source} selects what the replay reads: {@code candles} (the legacy 1-min DB + swingmaster
 * engine), {@code ticks} (stream real ticks from {@code tickCsvPath} through the live TickBarAdapter into
 * the chart — the breakout tick→bar→UI pipeline), or {@code barlog} (stream AmiBroker's own 15-min bars from
 * {@code barLogPath} through the oracle-validated BreakoutEngine — the full-history strategy replay with
 * bands and trade markers). Null/absent {@code source} behaves as {@code candles}.
 */
@ConfigurationProperties(prefix = "nqpulse.backtest")
public record BacktestProperties(String dbPath, String symbol, String source, String tickCsvPath, String barLogPath) {
}
