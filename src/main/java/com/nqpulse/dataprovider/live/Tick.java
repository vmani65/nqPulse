package com.nqpulse.dataprovider.live;

/**
 * One traded tick, the payload every tick source emits: the live AccelPix push stream, and the historical
 * tick CSV via {@code CsvTickProvider}. The bar pipeline ({@code TickBarAdapter}) consumes exactly three
 * fields — {@code receivedAtMillis} (the tick's timestamp, used for bar bucketing), {@code ltp} (the trade
 * price) and {@code volume} (the quantity of THIS trade, i.e. the per-tick increment, never a cumulative
 * day total) — so every source must fill those three with the same meaning.
 *
 * <p>{@code receivedAtMillis} is the exchange trade time when the source supplies one (AccelPix's trade
 * {@code time}, the CSV's Date/Time), and only falls back to the wall-clock receive time when it does not;
 * the name predates the push stream and is kept to avoid churning every caller. {@code oi} is open
 * interest when known. The remaining quote-snapshot fields ({@code open/high/low/close/bid/ask}) came from
 * the retired REST {@code /quote} poll; the trade stream and the CSV leave them 0 and nothing reads them.
 *
 * <p>This is intentionally a different type from the backtest-side 1-min OHLC {@code Bar}.
 */
public record Tick(
        String symbol,
        double ltp,
        double open,
        double high,
        double low,
        double close,
        double bid,
        double ask,
        long volume,
        long oi,
        long receivedAtMillis
) {
}
