package com.nqpulse.strategy.breakout;

/**
 * The volatility-tiered band offsets of breakout.afl, extracted so they can be expressed in either unit:
 * {@code percentOfLvwap=false} — the original absolute POINTS (Candidate H: ua-ud 7/40/40/110, la-ld
 * 90/80/50/70), frozen at whatever price level they were optimized at; {@code percentOfLvwap=true} — the
 * scale-free form, where each offset is a PERCENT of {@code lvwap}, so the channel keeps the same relative
 * geometry at NIFTY 10k, 25k or 100k. The tier thresholds (1.10/2.00/2.80 on {@code pct_hour}) are already
 * percentages and stay fixed in both modes. A NaN {@code pct_hour} (warm-up) falls through to the widest
 * tier, exactly like the AFL's nested IIf.
 */
public record BandParams(
        double ua, double ub, double uc, double ud,
        double la, double lb, double lc, double ld,
        boolean percentOfLvwap) {

    private static final double VT1 = 1.10;
    private static final double VT2 = 2.00;
    private static final double VT3 = 2.80;

    /** The original breakout.afl fixed-point offsets (Candidate H). */
    public static final BandParams CANDIDATE_H = new BandParams(7, 40, 40, 110, 90, 80, 50, 70, false);

    /**
     * The scale-free equivalent of Candidate H: each point offset becomes {@code points/referencePrice} as a
     * percent of lvwap, so at {@code lvwap == referencePrice} the bands are identical to the fixed-point
     * originals. {@code upperScale}/{@code lowerScale} multiply the upper and lower offset families — the
     * optimizer's two knobs (1.0/1.0 = pure Candidate H shape at the reference price).
     */
    public static BandParams percentOfCandidateH(double referencePrice, double upperScale, double lowerScale) {
        double u = 100.0 * upperScale / referencePrice;
        double l = 100.0 * lowerScale / referencePrice;
        return new BandParams(
                7 * u, 40 * u, 40 * u, 110 * u,
                90 * l, 80 * l, 50 * l, 70 * l,
                true);
    }

    /** Upper-band offset for the tier {@code pctHour} falls in, in price points (percent mode scales by lvwap). */
    public double upperOffset(double pctHour, double lvwap) {
        return points(tier(pctHour, ua, ub, uc, ud), lvwap);
    }

    /** Lower-band offset for the tier {@code pctHour} falls in, in price points (percent mode scales by lvwap). */
    public double lowerOffset(double pctHour, double lvwap) {
        return points(tier(pctHour, la, lb, lc, ld), lvwap);
    }

    private static double tier(double pctHour, double t1, double t2, double t3, double t4) {
        if (pctHour >= 0 && pctHour <= VT1) {
            return t1;
        }
        if (pctHour > VT1 && pctHour < VT2) {
            return t2;
        }
        if (pctHour > VT2 && pctHour < VT3) {
            return t3;
        }
        return t4;
    }

    private double points(double offset, double lvwap) {
        return percentOfLvwap ? offset * lvwap / 100.0 : offset;
    }
}
