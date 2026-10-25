package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the {@code --mode=validate} run, bound from {@code nqpulse.validate.*}. Points at the tick CSV
 * to replay and the AmiBroker trade-report file to diff against, with the operating timeframe and whether to
 * run the engine in literal-pct_hour mode (true to match an unmodified-AFL AmiBroker run).
 */
@ConfigurationProperties(prefix = "nqpulse.validate")
public record ValidateProperties(
        String tickCsvPath,
        String amiTradesPath,
        String symbol,
        int tf,
        boolean literal
) {
}
