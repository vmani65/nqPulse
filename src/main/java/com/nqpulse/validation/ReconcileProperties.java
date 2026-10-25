package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the {@code --mode=reconcile} run, bound from {@code nqpulse.reconcile.*}. Replays the tick CSV
 * through the Layer-2 pipeline (so it must match the AmiBroker reference's pct_hour mode and StopLossATR) and
 * diffs the resulting real-fill trades against the AmiBroker trade list. {@code entryTolSec} allows for the
 * ~1-bar regime-timing difference between our live engine and AmiBroker's parity expandLast.
 */
@ConfigurationProperties(prefix = "nqpulse.reconcile")
public record ReconcileProperties(
        String tickCsvPath,
        String amiTradesPath,
        String symbol,
        int tf,
        boolean literal,
        double stopLossAtr,
        long entryTolSec,
        long exitTolSec
) {
}
