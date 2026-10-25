package com.nqpulse.validation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.nqpulse.strategy.breakout.exec.Trade;
import com.nqpulse.strategy.breakout.exec.TradeLedger;

/**
 * Reconciles our Layer-2 trade ledger (real tick fills) against the AmiBroker trade list. Trades are matched
 * by side and entry bar (within {@code entryTolSec}, greedy, one-to-one). Each matched pair is then classified:
 * if our exit also aligns with AmiBroker's (within {@code exitTolSec}) it is the SAME trade and its price
 * differences are genuine execution slippage — our real-tick fills vs AmiBroker's idealised fills (stops at the
 * exact {@code entry ∓ ATR(14)} level with zero slippage, reverses at the breakout level). If the exit does not
 * align, the two are different exit events (path divergence — our live engine lags AmiBroker's parity by ~1 bar
 * and our tick re-entry counts differ), so their prices are not comparable and are reported separately, not as
 * slippage. This split is what makes the headline trustworthy. Pure and static; unit-tested directly.
 */
public final class TradeReconciliation {

    private TradeReconciliation() {
    }

    /** One matched AmiBroker/our trade pair, with the exit-price difference and whether it is the same trade. */
    public record Row(
            boolean isLong,
            long amiEntrySec, double amiEntry, long amiExitSec, double amiExit, double amiPoints,
            long ourEntrySec, double ourEntry, long ourExitSec, double ourExit, String ourReason,
            double exitDiff, boolean exitAligned, double pointsGap) {
    }

    public static Report reconcile(List<AmiTrade> reference, List<Trade> ours, long entryTolSec, long exitTolSec) {
        boolean[] used = new boolean[ours.size()];
        List<Row> rows = new ArrayList<>();
        int matched = 0;
        int cleanCount = 0;
        double cleanAbsEntry = 0;
        double cleanExit = 0;
        double cleanAbsExit = 0;
        double cleanAmiPoints = 0;
        double cleanOurPoints = 0;
        double cleanOurIdealizedPoints = 0;
        int divergentCount = 0;
        double divergentAmiPoints = 0;
        double divergentOurPoints = 0;
        List<Double> cleanAbsExitDiffs = new ArrayList<>();

        for (AmiTrade ref : reference) {
            int hit = match(ref, ours, used, entryTolSec);
            if (hit < 0) {
                continue;
            }
            used[hit] = true;
            matched++;
            Trade o = ours.get(hit);
            long ourEntrySec = o.entryMillis() / 1000;
            long ourExitSec = o.exitMillis() / 1000;
            double amiPoints = ref.isLong() ? ref.exitPrice() - ref.entryPrice() : ref.entryPrice() - ref.exitPrice();
            double ourPoints = TradeLedger.points(o);
            double exitDiff = o.exitPrice() - ref.exitPrice();
            boolean exitAligned = Math.abs(ourExitSec - ref.exitSec()) <= exitTolSec;
            double pointsGap = amiPoints - ourPoints;
            rows.add(new Row(ref.isLong(),
                    ref.entrySec(), ref.entryPrice(), ref.exitSec(), ref.exitPrice(), amiPoints,
                    ourEntrySec, o.entryPrice(), ourExitSec, o.exitPrice(), o.reason().name(),
                    exitDiff, exitAligned, pointsGap));
            if (exitAligned) {
                cleanCount++;
                cleanAbsEntry += Math.abs(o.entryPrice() - ref.entryPrice());
                cleanExit += exitDiff;
                cleanAbsExit += Math.abs(exitDiff);
                cleanAbsExitDiffs.add(Math.abs(exitDiff));
                cleanAmiPoints += amiPoints;
                cleanOurPoints += ourPoints;
                cleanOurIdealizedPoints += TradeLedger.idealizedPoints(o);
            } else {
                divergentCount++;
                divergentAmiPoints += amiPoints;
                divergentOurPoints += ourPoints;
            }
        }

        return new Report(reference.size(), ours.size(), matched,
                cleanCount, mean(cleanAbsEntry, cleanCount), mean(cleanExit, cleanCount),
                mean(cleanAbsExit, cleanCount), median(cleanAbsExitDiffs),
                cleanAmiPoints, cleanOurPoints, cleanOurIdealizedPoints,
                divergentCount, divergentAmiPoints, divergentOurPoints, rows);
    }

    private static int match(AmiTrade ref, List<Trade> ours, boolean[] used, long entryTolSec) {
        for (int i = 0; i < ours.size(); i++) {
            if (used[i]) {
                continue;
            }
            Trade o = ours.get(i);
            if (o.isLong() == ref.isLong() && Math.abs(o.entryMillis() / 1000 - ref.entrySec()) <= entryTolSec) {
                return i;
            }
        }
        return -1;
    }

    private static double mean(double sum, int count) {
        return count == 0 ? 0.0 : sum / count;
    }

    private static double median(List<Double> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    /**
     * Reconciliation outcome. The SAME-trade subset ({@code clean*}) is the trustworthy comparison: real-fill
     * slippage on trades that match AmiBroker on both legs. {@code cleanAmiPoints - cleanOurPoints} is the points
     * AmiBroker's idealised fills overstate. The divergent subset is reported but excluded from slippage.
     */
    public record Report(
            int referenceCount,
            int ourCount,
            int matched,
            int cleanCount,
            double cleanMeanAbsEntryDiff,
            double cleanMeanExitDiff,
            double cleanMeanAbsExitDiff,
            double cleanMedianAbsExitDiff,
            double cleanAmiPoints,
            double cleanOurPoints,
            double cleanOurIdealizedPoints,
            int divergentCount,
            double divergentAmiPoints,
            double divergentOurPoints,
            List<Row> rows) {

        public String summary() {
            double flaw = cleanAmiPoints - cleanOurIdealizedPoints;
            double slippage = cleanOurIdealizedPoints - cleanOurPoints;
            double divergentGap = divergentAmiPoints - divergentOurPoints;
            return String.format(
                    "reference=%d  ours=%d  matched=%d (%.1f%% of reference)%n%n"
                    + "SAME-TRADE (entry AND exit aligned): %d of %d matched%n"
                    + "  entry price : mean |diff| = %.2f%n"
                    + "  exit price  : median |diff| = %.2f   mean |diff| = %.2f   mean diff = %+.2f%n%n"
                    + "  points over these %d trades, three ways:%n"
                    + "    [A] AmiBroker literal AFL (SellPrice=ShortPrice)      = %.1f%n"
                    + "    [B] ours, idealized at stop/reverse LEVELS (ApplyStop) = %.1f%n"
                    + "    [C] ours, real tick fills                              = %.1f%n"
                    + "  => AFL exit-pricing flaw (A - B) = %.1f  (%.2f/trade)%n"
                    + "  => real execution slippage (B - C) = %.1f  (%.2f/trade)%n%n"
                    + "PATH-DIVERGENT (entry matched, exit not aligned): %d%n"
                    + "  points : AmiBroker = %.1f   ours = %.1f   gap = %.1f (different exit events — not comparable)",
                    referenceCount, ourCount, matched, pct(matched, referenceCount),
                    cleanCount, matched,
                    cleanMeanAbsEntryDiff,
                    cleanMedianAbsExitDiff, cleanMeanAbsExitDiff, cleanMeanExitDiff,
                    cleanCount,
                    cleanAmiPoints, cleanOurIdealizedPoints, cleanOurPoints,
                    flaw, cleanCount == 0 ? 0.0 : flaw / cleanCount,
                    slippage, cleanCount == 0 ? 0.0 : slippage / cleanCount,
                    divergentCount,
                    divergentAmiPoints, divergentOurPoints, divergentGap);
        }

        private static double pct(int n, int d) {
            return d == 0 ? 0.0 : 100.0 * n / d;
        }
    }
}
