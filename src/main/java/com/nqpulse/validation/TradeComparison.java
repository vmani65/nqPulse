package com.nqpulse.validation;

import java.util.List;

/**
 * Compares our engine's paired trades against the AmiBroker reference trades. A reference trade is
 * "matched" by our trade of the same side whose entry bar is within {@code entryTolSec}; among matched
 * pairs it also tracks how many agree on the entry <b>level</b> (within {@code priceTol}) and on the exit
 * bar. Greedy one-to-one matching in time order. Pure and static, so it is unit-tested directly.
 */
public final class TradeComparison {

    private TradeComparison() {
    }

    public static Report compare(List<AmiTrade> reference, List<AmiTrade> ours, long entryTolSec, double priceTol) {
        boolean[] ourUsed = new boolean[ours.size()];
        int matched = 0;
        int levelMatched = 0;
        int exitMatched = 0;
        for (AmiTrade ref : reference) {
            int hit = -1;
            for (int i = 0; i < ours.size(); i++) {
                if (ourUsed[i]) {
                    continue;
                }
                AmiTrade o = ours.get(i);
                if (o.isLong() == ref.isLong() && Math.abs(o.entrySec() - ref.entrySec()) <= entryTolSec) {
                    hit = i;
                    break;
                }
            }
            if (hit < 0) {
                continue;
            }
            ourUsed[hit] = true;
            matched++;
            AmiTrade o = ours.get(hit);
            if (Math.abs(o.entryPrice() - ref.entryPrice()) <= priceTol) {
                levelMatched++;
            }
            if (Math.abs(o.exitSec() - ref.exitSec()) <= entryTolSec) {
                exitMatched++;
            }
        }
        int extra = ours.size() - matched;
        int missed = reference.size() - matched;
        return new Report(reference.size(), ours.size(), matched, levelMatched, exitMatched, missed, extra);
    }

    /** Outcome of a comparison; {@link #summary()} renders the headline percentages. */
    public record Report(int referenceCount, int ourCount, int matchedEntries,
                         int levelMatches, int exitMatches, int missed, int extra) {

        public String summary() {
            return String.format(
                    "reference=%d  ours=%d%n"
                    + "matched entries : %d  (%.1f%% of reference)%n"
                    + "  level agree    : %d  (%.1f%% of matched)%n"
                    + "  exit-bar agree : %d  (%.1f%% of matched)%n"
                    + "missed (in AmiBroker, not ours) : %d%n"
                    + "extra  (ours, not in AmiBroker) : %d",
                    referenceCount, ourCount,
                    matchedEntries, pct(matchedEntries, referenceCount),
                    levelMatches, pct(levelMatches, matchedEntries),
                    exitMatches, pct(exitMatches, matchedEntries),
                    missed, extra);
        }

        private static double pct(int n, int d) {
            return d == 0 ? 0.0 : 100.0 * n / d;
        }
    }
}
