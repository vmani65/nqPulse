package com.nqpulse.strategy.breakout.exec;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Plan;

/**
 * Bar-driven Layer-2 replay for the optimizer: the SAME {@link BreakoutPositionManager} lifecycle as the
 * tick replay, but each bar is walked as a deterministic four-point path (open → nearer extreme → farther
 * extreme → close), so a full-history run costs milliseconds instead of a tick pass. Fill accounting is the
 * owner's spec: orders fill AT their trigger levels with zero slippage — entries at the breakout level,
 * protective stops at the STOP level (entry ∓ ATR(14)·mult), reverses at the opposite breakout level — with
 * the one honest exception inherited from {@link OrderBook}: a session gap (or a level already passed when
 * armed) fills at the gapped path price, since no order can fill at a price the market never traded. No
 * slippage, no costs. Same arming order as the tick replay: a bar's plan rests before the next bar's path
 * is walked — no look-ahead.
 */
public final class BarLevelReplay {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int NO_ENTRY_BEFORE_MINUTE = 9 * 60 + 30;

    private BarLevelReplay() {
    }

    public static List<Trade> run(List<Bar> bars, BreakoutEngine engine, double stopLossAtr) {
        BreakoutPositionManager manager = new BreakoutPositionManager(stopLossAtr);
        List<Trade> trades = new ArrayList<>();
        boolean armed = false;
        for (Bar bar : bars) {
            if (armed) {
                walk(manager, bar, trades);
            }
            BarIndicators ind = engine.process(bar);
            manager.onBarClose(new Plan(
                    ind.iBuyPos(), ind.iBuy2High(), ind.iShort2Low(), ind.atr14(),
                    entriesAllowed(bar.windowEnd())));
            armed = true;
        }
        return trades;
    }

    /**
     * Walks one bar's deterministic price path against the resting orders: open, then the extreme nearer the
     * open, then the farther extreme, then the close — the standard single-pass bar-path convention, which
     * resolves which of two same-bar triggers is hit first without tick data. The four points are stamped at
     * the start, one third, two thirds and the last millisecond of the bar's own window, so it serves any bar
     * size (15-min bars here, 1-min history bars in the live warm-up).
     */
    public static void walk(BreakoutPositionManager manager, Bar bar, List<Trade> trades) {
        double open = bar.open();
        double nearer = (bar.high() - open) <= (open - bar.low()) ? bar.high() : bar.low();
        double farther = nearer == bar.high() ? bar.low() : bar.high();
        long t = bar.windowStart();
        long span = bar.windowEnd() - bar.windowStart();
        manager.onTick(t, open).ifPresent(trades::add);
        manager.onTick(t + span / 3, nearer).ifPresent(trades::add);
        manager.onTick(t + 2 * span / 3, farther).ifPresent(trades::add);
        manager.onTick(t + span - 1, bar.close()).ifPresent(trades::add);
    }

    private static boolean entriesAllowed(long millis) {
        ZonedDateTime time = Instant.ofEpochMilli(millis).atZone(IST);
        return time.getHour() * 60 + time.getMinute() >= NO_ENTRY_BEFORE_MINUTE;
    }
}
