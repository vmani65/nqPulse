package com.nqpulse.strategy.breakout.exec;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the {@code --mode=ledger} / {@code --mode=reproduce} runs, bound from {@code nqpulse.ledger.*}.
 * The ledger streams the tick CSV through the LIVE breakout engine and the Layer-2 position manager and
 * writes the trade ledger with real tick fill prices. {@code literal} matches the pct_hour mode of the
 * AmiBroker run we reconcile against; {@code stopLossAtr} is breakout.afl's StopLossATR (1.0).
 * {@code barLogPath}, when non-blank, makes {@code --mode=reproduce} drive the engine from the AmiBroker
 * per-bar log's own bars instead of tick-built bars — identical input bars to AmiBroker, so the trade list
 * is a pure strategy-logic comparison with no tick-data confound (and no F: drive needed).
 */
@ConfigurationProperties(prefix = "nqpulse.ledger")
public record LedgerProperties(
        String tickCsvPath,
        String barLogPath,
        String symbol,
        int tf,
        boolean literal,
        double stopLossAtr,
        String bandOffsets,
        boolean bandPercent,
        double bandReferencePrice
) {
}
