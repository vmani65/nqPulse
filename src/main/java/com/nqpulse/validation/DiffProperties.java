package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the {@code --mode=diff} run, bound from {@code nqpulse.diff.*}. Points at the AmiBroker per-bar
 * variable log to grade against, the operating timeframe the log was exported at, whether to run the engine
 * in literal-pct_hour mode (true to match an unmodified-AFL export), whether to run the hourly regime in
 * parity (within-period look-ahead, matching AmiBroker's TimeFrameExpand) rather than live-causal, and how
 * many leading warm-up bars to exclude from the "first steady-state divergence" headline.
 */
@ConfigurationProperties(prefix = "nqpulse.diff")
public record DiffProperties(
        String logPath,
        String symbol,
        int tf,
        boolean literal,
        boolean parity,
        int warmupBars
) {
}
