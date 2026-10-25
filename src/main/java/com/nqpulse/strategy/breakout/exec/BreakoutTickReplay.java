package com.nqpulse.strategy.breakout.exec;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.CsvTickProvider;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.strategy.breakout.BandParams;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.TickBarAdapter;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Plan;

/**
 * Drives the full Layer-1 + Layer-2 pipeline over a tick CSV and returns the round-trip trades with real tick
 * fill prices. Shared by the ledger run and the AmiBroker reconciliation so both execute identically.
 *
 * <p>Each completed 15-min bar is processed by the LIVE breakout engine (parity's expandLast needs future
 * bars and cannot price fills causally), and its regime/levels arm orders for the <i>next</i> bar
 * ({@code onBarClose}); then the current tick — which is that next bar's first tick — is matched
 * ({@code onTick}). Orders are therefore armed from the last <i>closed</i> bar, before any tick of the new bar
 * is matched, so there is no look-ahead.
 */
public final class BreakoutTickReplay {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int NO_ENTRY_BEFORE_MINUTE = 9 * 60 + 30;

    private BreakoutTickReplay() {
    }

    public static List<Trade> run(String tickCsvPath, String symbol, int tf, boolean literal, double stopLossAtr) {
        return run(tickCsvPath, symbol, tf, literal, stopLossAtr, BandParams.CANDIDATE_H);
    }

    /** Same drive loop with explicit band offsets — re-scores an optimizer candidate on REAL tick fills. */
    public static List<Trade> run(String tickCsvPath, String symbol, int tf, boolean literal, double stopLossAtr,
                                  BandParams bands) {
        TickBarAdapter adapter = new TickBarAdapter(tf);
        BreakoutEngine engine = new BreakoutEngine(literal, false, bands);
        BreakoutPositionManager manager = new BreakoutPositionManager(stopLossAtr);
        List<Trade> trades = new ArrayList<>();

        try (CsvTickProvider provider = new CsvTickProvider(tickCsvPath, symbol)) {
            Tick tick;
            while ((tick = provider.next()) != null) {
                Bar completed = adapter.accept(tick);
                if (completed != null) {
                    BarIndicators ind = engine.process(completed);
                    manager.onBarClose(planFrom(ind, tick.receivedAtMillis()));
                }
                manager.onTick(tick.receivedAtMillis(), tick.ltp()).ifPresent(trades::add);
            }
        }
        return trades;
    }

    /** Builds the next bar's order plan from a closed bar's Layer-1 output; entries are allowed from 09:30 IST. */
    private static Plan planFrom(BarIndicators ind, long nextBarMillis) {
        return new Plan(ind.iBuyPos(), ind.iBuy2High(), ind.iShort2Low(), ind.atr14(), entriesAllowed(nextBarMillis));
    }

    private static boolean entriesAllowed(long millis) {
        ZonedDateTime t = Instant.ofEpochMilli(millis).atZone(IST);
        return t.getHour() * 60 + t.getMinute() >= NO_ENTRY_BEFORE_MINUTE;
    }
}
