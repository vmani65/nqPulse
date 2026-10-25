package com.nqpulse.strategy.breakout.exec;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects the Layer-2 round-trip {@link Trade}s of a run and summarises them. Points are signed index
 * points captured at the REAL tick fill prices: {@code exit - entry} for a long, {@code entry - exit} for a
 * short. The summary is the quick sanity check on a ledger (trade count, long/short and stop/reverse split,
 * total points, win rate) before the trade-by-trade reconciliation against AmiBroker.
 */
public final class TradeLedger {

    private final List<Trade> trades = new ArrayList<>();

    public void add(Trade trade) {
        trades.add(trade);
    }

    public List<Trade> trades() {
        return List.copyOf(trades);
    }

    /** Signed points the trade made at its REAL tick fill prices (positive = profit, for both long and short). */
    public static double points(Trade trade) {
        return trade.isLong() ? trade.exitPrice() - trade.entryPrice() : trade.entryPrice() - trade.exitPrice();
    }

    /**
     * Signed points at the order TRIGGER levels — the idealised fills a correct backtest books (entry at the
     * breakout level, exit at the stop/reverse level, zero slippage). This is the {@code ApplyStop}-equivalent
     * P&amp;L; {@link #points} minus this is the realistic execution slippage.
     */
    public static double idealizedPoints(Trade trade) {
        return trade.isLong() ? trade.exitLevel() - trade.entryLevel() : trade.entryLevel() - trade.exitLevel();
    }

    public Summary summary() {
        int longs = 0;
        int shorts = 0;
        int stops = 0;
        int reverses = 0;
        int wins = 0;
        double realized = 0;
        double idealized = 0;
        for (Trade trade : trades) {
            if (trade.isLong()) {
                longs++;
            } else {
                shorts++;
            }
            if (trade.reason() == Trade.ExitReason.STOP) {
                stops++;
            } else {
                reverses++;
            }
            double points = points(trade);
            realized += points;
            idealized += idealizedPoints(trade);
            if (points > 0) {
                wins++;
            }
        }
        return new Summary(trades.size(), longs, shorts, stops, reverses, realized, idealized, wins);
    }

    /**
     * Headline counts for a ledger. {@code idealizedPoints} = P&amp;L at the trigger levels (zero-slippage, the
     * {@code ApplyStop}-equivalent / correct-backtest number); {@code totalPoints} = at real tick fills; their
     * difference is the slippage. {@link #format()} renders the one-block summary.
     */
    public record Summary(int total, int longs, int shorts, int stops, int reverses,
                          double totalPoints, double idealizedPoints, int wins) {

        public String format() {
            return String.format(
                    "trades=%d (long %d / short %d)%n"
                    + "exits: stop %d / reverse %d%n"
                    + "idealized points (fills at levels, zero slippage) = %.2f%n"
                    + "real-fill points (actual tick fills)             = %.2f%n"
                    + "slippage (idealized - real)                      = %.2f  (%.2f pts/trade)%n"
                    + "wins=%d (%.1f%%)",
                    total, longs, shorts, stops, reverses,
                    idealizedPoints, totalPoints, idealizedPoints - totalPoints,
                    total == 0 ? 0.0 : (idealizedPoints - totalPoints) / total,
                    wins, total == 0 ? 0.0 : 100.0 * wins / total);
        }
    }
}
