package com.nqpulse.validation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.nqpulse.strategy.breakout.BarIndicators;

/**
 * Column-by-column diff of our {@link BarIndicators} against the AmiBroker per-bar log ({@link AmiBarLogReader}).
 * For each bar it compares every diffed field — in the order breakout.afl computes them (OHLC → VWAP/ATR →
 * hourly regime → len/lvwap → bands → signal cascade) — so the <i>first</i> field that diverges, on the first
 * bar it diverges, points straight at the broken stage; everything downstream of it is just fallout.
 *
 * <p>Each field carries a tolerance. Booleans/ints compare exactly; price-like doubles allow a small absolute
 * slack so AmiBroker's float32 rounding (and its 4–6 dp logging) does not register as a mismatch — the
 * structural divergences this is built to find (a flipped {@code istate}, a wrong {@code len}, a missing
 * {@code Buy}) dwarf that slack. {@code NaN} on both sides (AFL-null vs our null) is a match; one-sided
 * {@code NaN} is a mismatch.
 *
 * <p>Warm-up bars (before the hourly regime and {@code lvwap} windows fill) are still compared but reported
 * separately: AmiBroker has first-day Null quirks (e.g. {@code BarsSince} before its first trigger) the engine
 * does not reproduce, so the headline "first steady-state divergence" ignores bars below {@code warmupBars}.
 */
public final class ColumnDiff {

    /** Extracts a field from {@link BarIndicators} as a double (booleans → 1/0, ints widened, doubles incl. NaN). */
    @FunctionalInterface
    interface Extractor {
        double apply(BarIndicators b);
    }

    /** One diffed field: its display name, the matching log column, the match tolerance, and how to read it from our output. */
    record FieldSpec(String name, String logColumn, double tol, Extractor extractor) {
    }

    private static final double EXACT = 0.5;

    /** All diffed fields, in breakout.afl evaluation order — the order matters: the first mismatch is the cause. */
    static final List<FieldSpec> FIELDS = List.of(
            new FieldSpec("open", "open", 0.005, BarIndicators::open),
            new FieldSpec("high", "high", 0.005, BarIndicators::high),
            new FieldSpec("low", "low", 0.005, BarIndicators::low),
            new FieldSpec("close", "close", 0.005, BarIndicators::close),
            new FieldSpec("volume", "volume", EXACT, b -> b.volume()),
            new FieldSpec("barsSoFarToday", "bars_so_far_today", EXACT, b -> b.barsSoFarToday()),
            new FieldSpec("startBar", "startbar", EXACT, b -> b.startBar()),
            new FieldSpec("newDay", "newday", EXACT, b -> b.newDay() ? 1 : 0),
            new FieldSpec("newMonth", "newmonth", EXACT, b -> b.newMonth() ? 1 : 0),
            new FieldSpec("vwap", "vwap", 0.05, BarIndicators::vwap),
            new FieldSpec("yVwap", "yvwap", 0.05, BarIndicators::yVwap),
            new FieldSpec("atrIntraday", "atrIntraday", 0.02, BarIndicators::atrIntraday),
            new FieldSpec("atr14", "ATR14", 0.20, BarIndicators::atr14),
            new FieldSpec("hourlyAtr", "iHATR", 0.50, BarIndicators::hourlyAtr),
            new FieldSpec("hourlyLr", "iHLR", 0.50, BarIndicators::hourlyLr),
            new FieldSpec("istate", "istate", EXACT, b -> b.istate()),
            new FieldSpec("iPRBATR", "iPRBATR", 0.10, BarIndicators::iPRBATR),
            new FieldSpec("len", "len", EXACT, b -> b.len()),
            new FieldSpec("lvwap", "lvwap", 0.50, BarIndicators::lvwap),
            new FieldSpec("hHour", "h_hour", 0.01, BarIndicators::hHour),
            new FieldSpec("lHour", "l_hour", 0.01, BarIndicators::lHour),
            new FieldSpec("pctHour", "pct_hour", 1e-4, BarIndicators::pctHour),
            new FieldSpec("upper", "upper", 0.60, BarIndicators::upper),
            new FieldSpec("lower", "lower", 0.60, BarIndicators::lower),
            new FieldSpec("iBuy", "iBuy", EXACT, b -> b.iBuy() ? 1 : 0),
            new FieldSpec("iBuy2", "iBuy2", EXACT, b -> b.iBuy2() ? 1 : 0),
            new FieldSpec("iShort2", "iShort2", EXACT, b -> b.iShort2() ? 1 : 0),
            new FieldSpec("iBuyPos", "iBuyPos", EXACT, b -> b.iBuyPos() ? 1 : 0),
            new FieldSpec("iShortPos", "iShortPos", EXACT, b -> b.iShortPos() ? 1 : 0),
            new FieldSpec("iBuy2High", "iBuy2High", 0.05, BarIndicators::iBuy2High),
            new FieldSpec("iShort2Low", "iShort2Low", 0.05, BarIndicators::iShort2Low),
            new FieldSpec("stopLong", "StopLong", EXACT, b -> b.stopLong() ? 1 : 0),
            new FieldSpec("stopShort", "StopShort", EXACT, b -> b.stopShort() ? 1 : 0),
            new FieldSpec("buy", "Buy_final", EXACT, b -> b.buy() ? 1 : 0),
            new FieldSpec("sell", "Sell_final", EXACT, b -> b.sell() ? 1 : 0),
            new FieldSpec("shortSignal", "Short_final", EXACT, b -> b.shortSignal() ? 1 : 0),
            new FieldSpec("cover", "Cover_final", EXACT, b -> b.cover() ? 1 : 0));

    /** A single field mismatch on one bar: which field, our value, AmiBroker's value. */
    public record FieldDiff(String field, double ours, double ami) {
    }

    /** Running per-field divergence stats: how many bars mismatched and where it first happened. */
    static final class FieldStat {
        int count;
        int firstBar = -1;
        long firstTimeSec;
        double firstOurs;
        double firstAmi;
    }

    /** The full diff outcome across all bars: per-field stats plus the first bar that diverges in steady state (with its field dump). */
    public record Report(
            int barsCompared,
            int warmupBars,
            Map<String, FieldStat> perField,
            int firstSteadyBar,
            long firstSteadyTimeSec,
            List<FieldDiff> firstSteadyDiffs,
            int firstAnyBar,
            long firstAnyTimeSec) {

        /** Human-readable report: per-field summary in AFL order, then the first steady-state diverging bar's field dump. */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("bars compared: ").append(barsCompared)
                    .append("   warmup cutoff: bar ").append(warmupBars).append("\n");
            sb.append("first diverging bar overall: ")
                    .append(firstAnyBar < 0 ? "none" : ("bar " + firstAnyBar + " @ " + firstAnyTimeSec)).append("\n");
            sb.append("first STEADY-STATE diverging bar (>= warmup): ")
                    .append(firstSteadyBar < 0 ? "none" : ("bar " + firstSteadyBar + " @ " + firstSteadyTimeSec)).append("\n");

            sb.append("\n== per-field divergence (AFL order) ==\n");
            for (FieldSpec spec : FIELDS) {
                FieldStat st = perField.get(spec.name());
                sb.append(String.format("%-16s %7d", spec.name(), st.count));
                if (st.count > 0) {
                    sb.append(String.format("   first @ bar %d (%d)  ours=%.6f ami=%.6f",
                            st.firstBar, st.firstTimeSec, st.firstOurs, st.firstAmi));
                }
                sb.append("\n");
            }

            if (!firstSteadyDiffs.isEmpty()) {
                sb.append("\n== first steady-state diverging bar field dump (bar ")
                        .append(firstSteadyBar).append(") ==\n");
                for (FieldDiff d : firstSteadyDiffs) {
                    sb.append(String.format("  %-16s ours=%.6f  ami=%.6f%n", d.field(), d.ours(), d.ami()));
                }
            }
            return sb.toString();
        }
    }

    private ColumnDiff() {
    }

    /** Compares one bar's worth of output to a log row, returning every field that diverges (in AFL order). */
    static List<FieldDiff> diffBar(BarIndicators a, Map<String, Double> e) {
        List<FieldDiff> diffs = new ArrayList<>();
        for (FieldSpec spec : FIELDS) {
            double ours = spec.extractor().apply(a);
            double ami = e.getOrDefault(spec.logColumn(), Double.NaN);
            if (!matches(ours, ami, spec.tol())) {
                diffs.add(new FieldDiff(spec.name(), ours, ami));
            }
        }
        return diffs;
    }

    /** Two values match when both are NaN, or both are finite and within {@code tol}. One-sided NaN never matches. */
    static boolean matches(double ours, double ami, double tol) {
        boolean ourNaN = Double.isNaN(ours);
        boolean amiNaN = Double.isNaN(ami);
        if (ourNaN || amiNaN) {
            return ourNaN && amiNaN;
        }
        return Math.abs(ours - ami) <= tol;
    }

    /**
     * Diffs the engine's output against the log, bar-for-bar (the two lists are parallel — the i-th
     * {@link BarIndicators} is the engine fed the i-th log row's bar). Accumulates per-field stats and records
     * the first diverging bar both overall and at/after {@code warmupBars}.
     */
    public static Report compare(List<BarIndicators> ours, List<AmiBarLogReader.Row> ami, int warmupBars) {
        Map<String, FieldStat> perField = new LinkedHashMap<>();
        for (FieldSpec spec : FIELDS) {
            perField.put(spec.name(), new FieldStat());
        }
        int firstAnyBar = -1;
        long firstAnyTimeSec = 0;
        int firstSteadyBar = -1;
        long firstSteadyTimeSec = 0;
        List<FieldDiff> firstSteadyDiffs = List.of();

        int n = Math.min(ours.size(), ami.size());
        for (int i = 0; i < n; i++) {
            List<FieldDiff> diffs = diffBar(ours.get(i), ami.get(i).cols());
            long ts = ami.get(i).timeSec();
            for (FieldDiff d : diffs) {
                FieldStat st = perField.get(d.field());
                st.count++;
                if (st.firstBar < 0) {
                    st.firstBar = i;
                    st.firstTimeSec = ts;
                    st.firstOurs = d.ours();
                    st.firstAmi = d.ami();
                }
            }
            if (!diffs.isEmpty()) {
                if (firstAnyBar < 0) {
                    firstAnyBar = i;
                    firstAnyTimeSec = ts;
                }
                if (firstSteadyBar < 0 && i >= warmupBars) {
                    firstSteadyBar = i;
                    firstSteadyTimeSec = ts;
                    firstSteadyDiffs = diffs;
                }
            }
        }
        return new Report(n, warmupBars, perField,
                firstSteadyBar, firstSteadyTimeSec, firstSteadyDiffs, firstAnyBar, firstAnyTimeSec);
    }
}
