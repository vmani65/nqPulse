package com.nqpulse.validation;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Config for the staged exhaustive sweep ({@code --mode=optimize-staged}). Grids are {@code min:max:step}
 * in POINTS AT {@code referencePrice} (converted to percent-of-lvwap internally, so a value means the same
 * thing across the whole window). Stage 1 exhaustively steps the dominant offsets (ua/ud tier-1+4 upper,
 * la/ld tier-1+4 lower; tiers 2-3 held at Candidate-H values); Stage 2 exhaustively refines ub/uc/lb/lc
 * around the {@code topK} Stage-1 survivors. Eligibility: in-sample trades/month within
 * [{@code minTradesPerMonth}, {@code maxTradesPerMonth}] and win% ≥ {@code minWinPct} (level-fill
 * accounting). In-sample = {@code isStart}..{@code isEnd} inclusive; holdout = everything after; bars are
 * loaded from {@code barsFrom} so the engine is warm before the in-sample window opens.
 */
@ConfigurationProperties(prefix = "nqpulse.optstaged")
public record StagedOptimizeProperties(
        String dbPath,
        String symbol,
        double referencePrice,
        String barsFrom,
        String isStart,
        String isEnd,
        String hoEnd,
        String uaGrid,
        String udGrid,
        String laGrid,
        String ldGrid,
        String ubGrid,
        String ucGrid,
        String lbGrid,
        String lcGrid,
        int topK,
        double minTradesPerMonth,
        double maxTradesPerMonth,
        double minWinPct,
        int threads) {
}
