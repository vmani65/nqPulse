package com.nqpulse.strategy.backtest.swingmaster;

import com.nqpulse.strategy.backtest.swingmaster.OhlcCandle;

import java.util.List;

/** Static math utilities used by SwingSignalEngine. */
public final class IndicatorUtils {

    private IndicatorUtils() {}

    // ------------------------------------------------------------------ ATR --

    /** True Range of a single bar given the previous close. */
    public static double trueRange(OhlcCandle c, double prevClose) {
        double hl  = c.high() - c.low();
        double hpc = Math.abs(c.high() - prevClose);
        double lpc = Math.abs(c.low()  - prevClose);
        return Math.max(hl, Math.max(hpc, lpc));
    }

    /**
     * Wilder's ATR of the last {@code period} candles.
     * Returns NaN if fewer than period+1 candles provided.
     */
    public static double atr(List<OhlcCandle> candles, int period) {
        if (candles.size() < period + 1) return Double.NaN;
        double[] series = atrSeries(candles, period);
        return series[series.length - 1];
    }

    /**
     * Full Wilder ATR series (same length as input).
     * First {@code period-1} values are NaN.
     */
    public static double[] atrSeries(List<OhlcCandle> candles, int period) {
        int n = candles.size();
        double[] tr  = new double[n];
        double[] atr = new double[n];

        tr[0] = candles.get(0).high() - candles.get(0).low();
        for (int i = 1; i < n; i++) {
            tr[i] = trueRange(candles.get(i), candles.get(i - 1).close());
        }

        for (int i = 0; i < period - 1 && i < n; i++) atr[i] = Double.NaN;
        if (n < period) return atr;

        // AFL: seed at index period-1 (average of first period TRs)
        double seed = 0;
        for (int i = 0; i < period; i++) seed += tr[i];
        seed /= period;
        atr[period - 1] = seed;

        // Wilder smoothing
        for (int i = period; i < n; i++) {
            atr[i] = (atr[i - 1] * (period - 1) + tr[i]) / period;
        }
        return atr;
    }

    /**
     * Wilder ATR series computed in float32 at each step (matches AFL's internal precision).
     * First {@code period-1} values are NaN.
     */
    public static double[] atrSeriesFloat(List<OhlcCandle> candles, int period) {
        int n = candles.size();
        float[] tr  = new float[n];
        double[] atr = new double[n];

        // AFL stores OHLCV as float32 — cast inputs BEFORE subtraction to match AFL TR
        tr[0] = (float)candles.get(0).high() - (float)candles.get(0).low();
        for (int i = 1; i < n; i++) {
            OhlcCandle c = candles.get(i), p = candles.get(i - 1);
            float h = (float)c.high(), l = (float)c.low(), pc = (float)p.close();
            float hl  = h - l;
            float hpc = Math.abs(h - pc);
            float lpc = Math.abs(l - pc);
            tr[i] = Math.max(hl, Math.max(hpc, lpc));
        }

        for (int i = 0; i < period - 1 && i < n; i++) atr[i] = Double.NaN;
        if (n < period) return atr;

        // Seed in float32
        float seed = 0;
        for (int i = 0; i < period; i++) seed += tr[i];
        seed /= period;
        atr[period - 1] = seed;

        // Wilder smoothing in float32 at each step
        for (int i = period; i < n; i++) {
            float prev = (float) atr[i - 1];
            atr[i] = (prev * (period - 1) + tr[i]) / period;
        }
        return atr;
    }

    // -------------------------------------------------------- Linear Reg -----

    /**
     * LR fitted value at the LAST point of a rolling window.
     * Equivalent to AFL's {@code LinearReg(array, period)} at the current bar.
     * Returns NaN if fewer than {@code period} values available.
     */
    public static double linearRegValue(double[] values, int period) {
        int n = values.length;
        if (n < period) return Double.NaN;
        int offset = n - period;
        double sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        for (int i = 0; i < period; i++) {
            double x = i, y = values[offset + i];
            if (Double.isNaN(y)) return Double.NaN;
            sumX += x; sumY += y; sumXY += x * y; sumX2 += x * x;
        }
        double denom = period * sumX2 - sumX * sumX;
        if (denom == 0) return sumY / period;
        double slope = (period * sumXY - sumX * sumY) / denom;
        double intercept = (sumY - slope * sumX) / period;
        return intercept + slope * (period - 1);   // fitted value at x = period-1 (last bar)
    }

    /**
     * Rolling LR fitted-value series (same length as input).
     * Bars before period-1 are NaN.
     */
    public static double[] linearRegSeries(double[] values, int period) {
        double[] result = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            if (i < period - 1) { result[i] = Double.NaN; continue; }
            double[] window = new double[period];
            System.arraycopy(values, i - period + 1, window, 0, period);
            result[i] = linearRegValue(window, period);
        }
        return result;
    }

    /**
     * LR fitted value computed in float32 arithmetic (matching AFL's internal precision).
     * All sums and final result stay in float32.
     */
    public static double linearRegValueFloat(double[] values, int period) {
        int n = values.length;
        if (n < period) return Double.NaN;
        int offset = n - period;
        float sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        for (int i = 0; i < period; i++) {
            float x = i, y = (float) values[offset + i];
            if (Float.isNaN(y)) return Double.NaN;
            sumX += x; sumY += y; sumXY += x * y; sumX2 += x * x;
        }
        float denom = period * sumX2 - sumX * sumX;
        if (denom == 0) return sumY / period;
        float slope = (period * sumXY - sumX * sumY) / denom;
        float intercept = (sumY - slope * sumX) / period;
        return intercept + slope * (period - 1);
    }

    /**
     * Rolling LR series computed in float32 (for AFL precision matching).
     */
    public static double[] linearRegSeriesFloat(double[] values, int period) {
        double[] result = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            if (i < period - 1) { result[i] = Double.NaN; continue; }
            double[] window = new double[period];
            System.arraycopy(values, i - period + 1, window, 0, period);
            result[i] = linearRegValueFloat(window, period);
        }
        return result;
    }

    // -------------------------------------------------------- PercentRank ----

    /**
     * AFL PercentRank(series, period): compares current against the last {@code period}
     * prior bars (not period-1), divides by {@code period}.
     * AFL formula: 100 * count(prior[period] < current) / period.
     * Requires n >= period+1 (period prior values + 1 current value).
     * Comparison uses float32 to match AFL's internal float32 arithmetic.
     */
    public static double percentRank(double[] values, int period) {
        int n = values.length;
        if (n < period + 1) return Double.NaN;
        double current = values[n - 1];
        if (Double.isNaN(current)) return Double.NaN;

        int start = n - period - 1;   // first of the period prior bars
        int below = 0;
        float fCurrent = (float) current;
        for (int i = start; i < n - 1; i++) {   // period iterations
            if (Double.isNaN(values[i])) return Double.NaN;
            if ((float) values[i] < fCurrent) below++;
        }
        return 100.0 * below / period;
    }
}
