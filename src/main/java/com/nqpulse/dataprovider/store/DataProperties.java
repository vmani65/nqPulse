package com.nqpulse.dataprovider.store;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the app-owned market-data store lives, bound from {@code nqpulse.data.*}. {@code path} is the SQLite
 * file (created on first run); {@code symbol} is the stored instrument's ticker as the vendor names it
 * (NIFTY-1, the continuous NIFTY future, is the only instrument); {@code historyDays} is how far back the
 * first backfill reaches. Prod overrides the path through the launcher's environment (NQPULSE_DATA_PATH).
 */
@ConfigurationProperties(prefix = "nqpulse.data")
public record DataProperties(
        String path,
        String symbol,
        int historyDays
) {
}
