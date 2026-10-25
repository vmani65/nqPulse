package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the parameter sweep ({@code --mode=optimize}). Bars come from the 1-min DB (aggregated to
 * 15-min, 2011-2024 — a 5x price range). The grid multiplies the Candidate-H offset shape, expressed as
 * percent-of-lvwap anchored at {@code referencePrice}, by every {@code upperScale} × {@code lowerScale}
 * combination ({@code *-min/-max/-step}). Each combo is scored on the in-sample window
 * ({@code isStart}..{@code isEnd}, ISO dates, entries inclusive/exclusive) and on everything outside it.
 * {@code threads} 0 = all cores. Results → {@code target/optimize-results.csv} + a ranked top table.
 */
@ConfigurationProperties(prefix = "nqpulse.optimize")
public record OptimizeProperties(
        String dbPath,
        String symbol,
        double referencePrice,
        double upperMin,
        double upperMax,
        double upperStep,
        double lowerMin,
        double lowerMax,
        double lowerStep,
        String isStart,
        String isEnd,
        int threads,
        int minTrades,
        double costPerTrade) {
}
