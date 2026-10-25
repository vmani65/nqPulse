package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the tick-level oracle diff ({@code --mode=tickdiff}): the per-tick log from
 * {@code breakout_printTickLogs.afl}, the per-bar log used to warm the engine on AmiBroker's own bars,
 * the engine's pct_hour mode (must match the AFL variant the logs were exported from), and the
 * barcount floor that drops snapshots captured before the chart session was properly set up.
 */
@ConfigurationProperties("nqpulse.tickdiff")
public record TickDiffProperties(
        String tickLogPath,
        String barLogPath,
        String symbol,
        boolean literal,
        long minBarCount) {
}
