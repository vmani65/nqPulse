package com.nqpulse.validation;

import java.util.List;

import com.nqpulse.strategy.breakout.exec.SignalPairing;

/**
 * AmiBroker-style scorecard for a list of level-fill trades ({@link SignalPairing.Round}), restricted to the
 * trades whose ENTRY falls in {@code [fromSec, toSec)} — the optimizer scores each parameter combo on an
 * in-sample and an out-of-sample window from one replay. Points are signed index points; {@code maxDrawdown}
 * is the deepest peak-to-trough drop of the cumulative-points curve in entry order; {@code netOverDd} is the
 * points-based CAR/MDD analogue the ranking uses. Trades with NaN prices (warm-up levels) are skipped.
 * {@code costPerTrade} is a round-trip points haircut applied to every trade (slippage + costs proxy) — with
 * zero-slippage level fills, a sweep otherwise systematically flatters high-trade-count parameter sets.
 */
public record TradeStats(
        int trades,
        double netPoints,
        double profitFactor,
        double winPct,
        double maxDrawdown,
        double netOverDd) {

    public static TradeStats of(List<SignalPairing.Round> rounds, long fromSec, long toSec, double costPerTrade) {
        int trades = 0;
        int wins = 0;
        double net = 0;
        double grossWin = 0;
        double grossLoss = 0;
        double equity = 0;
        double peak = 0;
        double maxDd = 0;
        for (SignalPairing.Round r : rounds) {
            if (Double.isNaN(r.entryPrice()) || Double.isNaN(r.exitPrice())) {
                continue;
            }
            if (r.entrySec() < fromSec || r.entrySec() >= toSec) {
                continue;
            }
            double pts = (r.isLong() ? r.exitPrice() - r.entryPrice() : r.entryPrice() - r.exitPrice()) - costPerTrade;
            trades++;
            net += pts;
            if (pts > 0) {
                wins++;
                grossWin += pts;
            } else {
                grossLoss -= pts;
            }
            equity += pts;
            peak = Math.max(peak, equity);
            maxDd = Math.max(maxDd, peak - equity);
        }
        double pf = grossLoss > 0 ? grossWin / grossLoss : (grossWin > 0 ? Double.POSITIVE_INFINITY : 0);
        double winPct = trades == 0 ? 0 : 100.0 * wins / trades;
        double netOverDd = maxDd > 0 ? net / maxDd : 0;
        return new TradeStats(trades, net, pf, winPct, maxDd, netOverDd);
    }
}
