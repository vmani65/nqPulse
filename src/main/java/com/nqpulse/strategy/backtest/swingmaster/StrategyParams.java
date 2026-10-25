package com.nqpulse.strategy.backtest.swingmaster;

/**
 * All optimizable parameters for the Swing Master strategy.
 *
 * Since pctHour is currently fixed at 0 in the engine (tier-1 always active),
 * only UA/LA and the LR lengths + stop ATR multiplier meaningfully vary.
 * UB/UC/UD/LB/LC/LD are carried for completeness but don't affect results
 * until real pctHour is wired in.
 */
public record StrategyParams(
        int    periods,           // ATR(periods) on hourly bars for PRBATR — keep 145
        double ua, double ub, double uc, double ud,   // upper band offsets (tiers 1-4)
        double la, double lb, double lc, double ld,   // lower band offsets (tiers 1-4)
        int    len1, int len2, int len3, int len4,    // LinearReg(VWAP, lenX) windows
        double volT1, double volT2, double volT3,     // pctHour tier thresholds
        double slAtr                                   // stop = entry ± ATR(14) × slAtr
) {

    /** AFL hardcoded defaults — this is the baseline with known edge. */
    public static final StrategyParams DEFAULT = new StrategyParams(
            145,
            5, 120, 15, 60,
            20, 80,  5, 160,
            40, 35, 80, 20,
            0.32, 0.85, 1.3,
            2.0
    );

    @Override
    public String toString() {
        return String.format(
                "ua=%.0f la=%.0f len1=%d len2=%d len3=%d len4=%d sl=%.1f",
                ua, la, len1, len2, len3, len4, slAtr);
    }

    public String toCsvHeader() {
        return "ua,la,len1,len2,len3,len4,slAtr";
    }

    public String toCsvRow() {
        return String.format("%.0f,%.0f,%d,%d,%d,%d,%.1f",
                ua, la, len1, len2, len3, len4, slAtr);
    }
}
