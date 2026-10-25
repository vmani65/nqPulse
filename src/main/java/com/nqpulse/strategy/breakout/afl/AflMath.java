package com.nqpulse.strategy.breakout.afl;

/**
 * AmiBroker AFL math primitives, ported as plain static functions for the breakout.afl engine (Layer 1).
 *
 * <p>These are the windowed/array math functions the strategy leans on — {@code ATR}, {@code LinearReg},
 * {@code PercentRank}, {@code HHV}/{@code LLV}, {@code Sum} — expressed exactly as AmiBroker computes them so
 * Layer 1 can be diffed column-by-column against an AmiBroker reference export. They are deliberately pure
 * (no state, no bar type): each takes the raw values it needs and returns the value at the current
 * (last) bar. The engine owns the rolling windows and calls these per bar; keeping the math here makes it
 * unit-testable against hand-computed cases in isolation.
 *
 * <p><b>NaN = "not enough data" / AFL null.</b> A function returns NaN when the window is shorter than the
 * requested period, or when any value inside the window it must read is NaN — mirroring AFL's null
 * propagation (a null input bar makes the dependent output null).
 *
 * <p><b>Precision.</b> Everything here is double precision. AmiBroker keeps some intermediates in float32,
 * and for the hourly ATR&rarr;LinearReg&rarr;PercentRank chain those ULP differences can flip {@code istate}
 * on boundary bars (handoff §11.3, and it bit the swing_master port). Float32-parity variants are a known
 * follow-up to add at the validation gate if the double versions miss the AmiBroker export — not built ahead.
 */
public final class AflMath {

    private AflMath() {
    }

    /**
     * Wilder true range of a bar given the previous bar's close: the greatest of (High&minus;Low),
     * |High&minus;prevClose| and |Low&minus;prevClose|. For the first bar of a series there is no previous
     * close — pass {@code Double.NaN} and it returns High&minus;Low, matching AmiBroker's TR[0].
     */
    public static double trueRange(double high, double low, double prevClose) {
        if (Double.isNaN(prevClose)) {
            return high - low;
        }
        double highLow = high - low;
        double highPrevClose = Math.abs(high - prevClose);
        double lowPrevClose = Math.abs(low - prevClose);
        return Math.max(highLow, Math.max(highPrevClose, lowPrevClose));
    }

    /**
     * Wilder's ATR series over the given bars (AmiBroker {@code ATR(period)}). True range is built per bar
     * (TR[0] = High&minus;Low, no previous close); the ATR is seeded at index {@code period-1} with the
     * simple average of the first {@code period} true ranges, then smoothed recursively as
     * {@code atr[i] = (atr[i-1]*(period-1) + tr[i]) / period}. Elements before the seed index are NaN. The
     * three input arrays must be the same length and ordered oldest&rarr;newest.
     */
    public static double[] atr(double[] high, double[] low, double[] close, int period) {
        int n = high.length;
        double[] atr = new double[n];
        for (int i = 0; i < n; i++) {
            atr[i] = Double.NaN;
        }
        if (period < 1 || n < period) {
            return atr;
        }
        double[] tr = new double[n];
        tr[0] = high[0] - low[0];
        for (int i = 1; i < n; i++) {
            tr[i] = trueRange(high[i], low[i], close[i - 1]);
        }
        double seed = 0;
        for (int i = 0; i < period; i++) {
            seed += tr[i];
        }
        atr[period - 1] = seed / period;
        for (int i = period; i < n; i++) {
            atr[i] = (atr[i - 1] * (period - 1) + tr[i]) / period;
        }
        return atr;
    }

    /**
     * Endpoint of the least-squares regression line fitted over the last {@code period} values — AmiBroker's
     * {@code LinearReg(array, period)} read at the current bar. Returns NaN if fewer than {@code period}
     * values are available or any value in that window is NaN. With {@code period == 1} (degenerate line)
     * the regression collapses to the single value itself.
     */
    public static double linearRegEndpoint(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period) {
            return Double.NaN;
        }
        int offset = n - period;
        double sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        for (int i = 0; i < period; i++) {
            double x = i;
            double y = values[offset + i];
            if (Double.isNaN(y)) {
                return Double.NaN;
            }
            sumX += x;
            sumY += y;
            sumXY += x * y;
            sumX2 += x * x;
        }
        double denom = period * sumX2 - sumX * sumX;
        if (denom == 0) {
            return sumY / period;
        }
        double slope = (period * sumXY - sumX * sumY) / denom;
        double intercept = (sumY - slope * sumX) / period;
        return intercept + slope * (period - 1);
    }

    /**
     * AmiBroker {@code PercentRank(array, period)}: the percentage of the {@code period} values immediately
     * prior to the current (last) value that are strictly below it — {@code 100 * count(prior < current) /
     * period}. Note AmiBroker divides by {@code period}, not {@code period-1}, and compares against the
     * {@code period} bars BEFORE the current one, so at least {@code period + 1} values are required. Returns
     * NaN otherwise, or if the current value or any compared prior value is NaN.
     */
    public static double percentRank(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period + 1) {
            return Double.NaN;
        }
        double current = values[n - 1];
        if (Double.isNaN(current)) {
            return Double.NaN;
        }
        int start = n - period - 1;
        int below = 0;
        for (int i = start; i < n - 1; i++) {
            if (Double.isNaN(values[i])) {
                return Double.NaN;
            }
            if (values[i] < current) {
                below++;
            }
        }
        return 100.0 * below / period;
    }

    /**
     * Like {@link #linearRegEndpoint} but with all sums and the result kept in {@code float} (32-bit),
     * matching AmiBroker's internal precision. Used for the hourly ATR chain, where float32 vs double ULP
     * differences flip {@code istate} on boundary bars; the {@code double} version is fine elsewhere.
     */
    public static double linearRegEndpointFloat(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period) {
            return Double.NaN;
        }
        int offset = n - period;
        float sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        for (int i = 0; i < period; i++) {
            float x = i;
            float y = (float) values[offset + i];
            if (Float.isNaN(y)) {
                return Double.NaN;
            }
            sumX += x;
            sumY += y;
            sumXY += x * y;
            sumX2 += x * x;
        }
        float denom = period * sumX2 - sumX * sumX;
        if (denom == 0) {
            return sumY / period;
        }
        float slope = (period * sumXY - sumX * sumY) / denom;
        float intercept = (sumY - slope * sumX) / period;
        return intercept + slope * (period - 1);
    }

    /**
     * Like {@link #percentRank} but comparing in {@code float} (32-bit), matching AmiBroker. The current and
     * prior values are cast to float before the {@code <} test, so boundary ties resolve as AmiBroker's do.
     */
    public static double percentRankFloat(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period + 1) {
            return Double.NaN;
        }
        double current = values[n - 1];
        if (Double.isNaN(current)) {
            return Double.NaN;
        }
        float fCurrent = (float) current;
        int start = n - period - 1;
        int below = 0;
        for (int i = start; i < n - 1; i++) {
            if (Double.isNaN(values[i])) {
                return Double.NaN;
            }
            if ((float) values[i] < fCurrent) {
                below++;
            }
        }
        return 100.0 * below / period;
    }

    /**
     * Highest value over the last {@code period} values (AmiBroker {@code HHV}; the breakout {@code _h4} is
     * {@code HHV(High, 4)}). Returns NaN if fewer than {@code period} values are available or any value in
     * the window is NaN.
     */
    public static double hhv(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period) {
            return Double.NaN;
        }
        double max = Double.NEGATIVE_INFINITY;
        for (int i = n - period; i < n; i++) {
            if (Double.isNaN(values[i])) {
                return Double.NaN;
            }
            if (values[i] > max) {
                max = values[i];
            }
        }
        return max;
    }

    /**
     * Lowest value over the last {@code period} values (AmiBroker {@code LLV}; the breakout {@code _l4} is
     * {@code LLV(Low, 4)}). Returns NaN if fewer than {@code period} values are available or any value in
     * the window is NaN.
     */
    public static double llv(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period) {
            return Double.NaN;
        }
        double min = Double.POSITIVE_INFINITY;
        for (int i = n - period; i < n; i++) {
            if (Double.isNaN(values[i])) {
                return Double.NaN;
            }
            if (values[i] < min) {
                min = values[i];
            }
        }
        return min;
    }

    /**
     * Rolling sum of the last {@code period} values (AmiBroker {@code Sum(array, period)}). Returns NaN if
     * fewer than {@code period} values are available or any value in the window is NaN.
     */
    public static double sum(double[] values, int period) {
        int n = values.length;
        if (period < 1 || n < period) {
            return Double.NaN;
        }
        double total = 0;
        for (int i = n - period; i < n; i++) {
            if (Double.isNaN(values[i])) {
                return Double.NaN;
            }
            total += values[i];
        }
        return total;
    }
}
