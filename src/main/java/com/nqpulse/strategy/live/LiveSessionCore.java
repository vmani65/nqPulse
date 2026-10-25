package com.nqpulse.strategy.live;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.execution.Signal;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.TickBarAdapter;
import com.nqpulse.strategy.breakout.exec.BarLevelReplay;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Plan;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Position;
import com.nqpulse.strategy.breakout.exec.Trade;
import com.nqpulse.strategy.breakout.exec.TradeLedger;

/**
 * The live strategy loop with every I/O concern removed: the same Layer-1 + Layer-2 pipeline as
 * {@code BreakoutTickReplay} (bars from ticks, {@code BreakoutEngine.process} on each closed bar, resting orders
 * re-armed, each tick matched), fed through three entry points that a driver calls on ONE thread:
 * {@link #warmUp(Bar)} with historical 1-min bars, {@link #onTick(Tick)} with stitched and streamed ticks, and
 * {@link #onClock(long)} with the wall clock so a bar closes at its boundary without waiting for the next tick.
 * Everything here is deterministic given the same inputs, which is how it is tested: the same tick sequence
 * through this class and through the backtest replay must yield identical trades.
 *
 * <p><b>Clock-driven close vs the replay.</b> The replay closes a bar when the next bucket's first tick arrives
 * and freezes the pre-09:30 entry filter from that tick's time. Closing by clock instead means the day's last
 * bar is processed at its boundary, not at the next morning's first tick, so the filter is re-evaluated on
 * every tick and the orders re-armed the moment it flips; at the open that re-arm happens before the first
 * tick is matched, which is exactly the replay's state at that tick. Ticks older than the newest one already
 * fed (stitch overlap, a late tick for a bucket closed by the clock) are dropped and counted.
 *
 * <p><b>Position reconstruction (slice 3a).</b> The strategy is positional, so the position is a function of
 * the data, not of remembered state: each warm-up 1-min bar is walked against the resting orders with
 * {@link BarLevelReplay#walk}'s deterministic path (open, nearer extreme, farther extreme, close), the same
 * convention the optimizer uses and the same ambiguity rule AmiBroker lives with. A restart therefore comes up
 * long or short when history says so, with the protective stop armed off the frozen entry level. Fills booked
 * this way are at the level, not at a real tick, so a reconstructed trade's price is approximate; decisions
 * depend only on the level, so signals are not. Today's part of the history arrives as ticks (the stitch) and
 * is matched tick-accurately. No historical signal is emitted; reconstructed trades are counted separately.
 */
public final class LiveSessionCore {

    private static final Logger log = LoggerFactory.getLogger(LiveSessionCore.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int NO_ENTRY_BEFORE_MINUTE = 9 * 60 + 30;
    static final long CLOSE_GRACE_MS = 1_500;

    /** A snapshot of the session for logs and the live UI. */
    public record Status(Position position, double entryPrice, int warmBars, int barsClosed, long ticksSeen,
                         long ticksDropped, long lastBarMillis, double lastClose, boolean longRegime,
                         double buyLevel, double shortLevel, int trades, int reconstructedTrades,
                         double lastPrice, long lastTickMillis) {
    }

    /**
     * A bar event for the chart publisher: a closed bar with its indicators ({@code closed}, {@code warm} when
     * it came from warm-up history), or a forming-bar snapshot ({@code indicators} null). {@code signal} is
     * the label of the signal that fired on the bar so far, {@code position} the position after it.
     */
    public record Update(Bar bar, BarIndicators indicators, boolean closed, boolean warm, Position position, String signal) {
    }

    private static final long FORMING_EMIT_INTERVAL_MS = 200;

    private final String symbol;
    private final TickBarAdapter bars;
    private final BreakoutEngine engine;
    private final BreakoutPositionManager manager;
    private final Consumer<Signal> signals;
    private final Consumer<Update> updates;
    private final TradeLedger ledger = new TradeLedger();

    private long lastFedMillis = Long.MIN_VALUE;
    private BarIndicators lastBar;
    private boolean armedEntriesAllowed;
    private boolean live;
    private int warmBars;
    private int barsClosed;
    private int reconstructedTrades;
    private long ticksSeen;
    private long ticksDropped;
    private String formingSignal;
    private long lastFormingEmitMillis;
    private volatile double lastPrice = Double.NaN;
    private volatile long lastTickMillis;
    private volatile long lastProcessedMillis;

    public LiveSessionCore(String symbol, int tf, boolean literal, double stopLossAtr, Consumer<Signal> signals) {
        this(symbol, tf, literal, stopLossAtr, signals, update -> { });
    }

    /** {@code updates} receives bar events for the chart publisher; it is called on the caller's thread. */
    public LiveSessionCore(String symbol, int tf, boolean literal, double stopLossAtr, Consumer<Signal> signals,
                           Consumer<Update> updates) {
        this.symbol = symbol;
        this.bars = new TickBarAdapter(tf);
        this.engine = new BreakoutEngine(literal, false);
        this.manager = new BreakoutPositionManager(stopLossAtr);
        this.signals = signals;
        this.updates = updates;
    }

    /**
     * Feeds one historical 1-min bar (ascending order); bars at or before the newest input are skipped. The
     * bar first closes the base bar it rolls over (arming orders exactly as that bar's first tick would), then
     * its own price path is walked against the resting orders, so the position tracks history.
     */
    public void warmUp(Bar oneMin) {
        if (oneMin.windowEnd() - 1 <= lastFedMillis) {
            return;
        }
        Bar completed = bars.accept(oneMin);
        if (completed != null) {
            closeBar(completed, oneMin.windowStart());
        }
        if (lastBar != null) {
            Position before = manager.position();
            List<Trade> closed = new java.util.ArrayList<>(1);
            BarLevelReplay.walk(manager, oneMin, closed);
            for (Trade trade : closed) {
                ledger.add(trade);
                reconstructedTrades++;
            }
            if (manager.position() != before) {
                log.info("LIVE warm-up position {} -> {} at {} IST (bar-path fill at level {})",
                        before, manager.position(), ist(oneMin.windowStart()), fmt(manager.entryPrice()));
            }
        }
        lastFedMillis = oneMin.windowEnd() - 1;
        warmBars++;
    }

    /** Marks the end of warm-up and stitching: from here bar closes and fills are logged at INFO. */
    public void goLive() {
        live = true;
        log.info("LIVE go-live: {}", status());
    }

    /**
     * Applies one tick: closes the bar it rolls over (if any), re-arms when the 09:30 entry filter flips, then
     * matches it against the resting orders, emitting a signal for every position transition.
     */
    public void onTick(Tick tick) {
        ticksSeen++;
        long time = tick.receivedAtMillis();
        if (time < lastFedMillis) {
            ticksDropped++;
            return;
        }
        Bar completed = bars.accept(tick);
        if (completed != null) {
            closeBar(completed, time);
        }
        boolean allowed = entriesAllowed(time);
        if (lastBar != null && allowed != armedEntriesAllowed) {
            arm(allowed);
        }
        Position before = manager.position();
        Optional<Trade> trade = manager.onTick(time, tick.ltp());
        trade.ifPresent(ledger::add);
        boolean signalled = emit(before, manager.position(), tick, trade.orElse(null));
        lastFedMillis = Math.max(lastFedMillis, time);
        lastPrice = tick.ltp();
        lastTickMillis = time;
        long now = System.currentTimeMillis();
        lastProcessedMillis = now;
        if (live && (signalled || now - lastFormingEmitMillis >= FORMING_EMIT_INTERVAL_MS)) {
            lastFormingEmitMillis = now;
            updates.accept(new Update(bars.forming(), null, false, false, manager.position(), formingSignal));
        }
    }

    /** Closes the forming bar once the wall clock is past its end plus a grace period for in-flight ticks. */
    public void onClock(long nowMillis) {
        Bar forming = bars.forming();
        if (forming == null || nowMillis < forming.windowEnd() + CLOSE_GRACE_MS) {
            return;
        }
        Bar closed = bars.flush();
        closeBar(closed, nowMillis);
        lastFedMillis = Math.max(lastFedMillis, closed.windowEnd());
    }

    private void closeBar(Bar bar, long nextMillis) {
        lastBar = engine.process(bar);
        barsClosed++;
        arm(entriesAllowed(nextMillis));
        updates.accept(new Update(bar, lastBar, true, !live, manager.position(), formingSignal));
        formingSignal = null;
        if (live) {
            log.info("LIVE bar {} IST close {} regime {} buyLevel {} shortLevel {} atr14 {} position {}",
                    ist(bar.windowStart()), bar.close(), lastBar.iBuyPos() ? "LONG" : "SHORT",
                    fmt(lastBar.iBuy2High()), fmt(lastBar.iShort2Low()), fmt(lastBar.atr14()), manager.position());
        } else {
            log.debug("warm bar {} close {}", ist(bar.windowStart()), bar.close());
        }
    }

    private void arm(boolean entriesAllowed) {
        armedEntriesAllowed = entriesAllowed;
        manager.onBarClose(new Plan(lastBar.iBuyPos(), lastBar.iBuy2High(), lastBar.iShort2Low(), lastBar.atr14(), entriesAllowed));
    }

    /** Emits the signals a position change implies; returns whether any fired. The last label marks the bar. */
    private boolean emit(Position before, Position after, Tick tick, Trade trade) {
        List<String> types = transitions(before, after);
        for (String type : types) {
            boolean exit = type.equals("SELL") || type.equals("COVER");
            double price = exit && trade != null ? trade.exitPrice() : manager.entryPrice();
            signals.accept(new Signal(tick.receivedAtMillis(), symbol, type, price));
            formingSignal = type;
        }
        if (trade != null && live) {
            log.info("LIVE trade closed: {} {} -> {} pts {}", trade.isLong() ? "LONG" : "SHORT",
                    trade.entryPrice(), trade.exitPrice(), fmt(TradeLedger.points(trade)));
        }
        return !types.isEmpty();
    }

    /** The signal labels a position change implies, in execution order (an exit before the reverse's entry). */
    static List<String> transitions(Position before, Position after) {
        if (before == after) {
            return List.of();
        }
        return switch (before) {
            case FLAT -> List.of(after == Position.LONG ? "BUY" : "SHORT");
            case LONG -> after == Position.FLAT ? List.of("SELL") : List.of("SELL", "SHORT");
            case SHORT -> after == Position.FLAT ? List.of("COVER") : List.of("COVER", "BUY");
        };
    }

    /** breakout.afl's opening filter: no new entries before 09:30 IST (exits are never filtered). */
    static boolean entriesAllowed(long millis) {
        ZonedDateTime t = Instant.ofEpochMilli(millis).atZone(IST);
        return t.getHour() * 60 + t.getMinute() >= NO_ENTRY_BEFORE_MINUTE;
    }

    public Status status() {
        return new Status(manager.position(), manager.entryPrice(), warmBars, barsClosed, ticksSeen, ticksDropped,
                lastBar == null ? 0 : lastBar.timeSeconds() * 1000L, lastBar == null ? Double.NaN : lastBar.close(),
                lastBar != null && lastBar.iBuyPos(), lastBar == null ? Double.NaN : lastBar.iBuy2High(),
                lastBar == null ? Double.NaN : lastBar.iShort2Low(), ledger.trades().size(), reconstructedTrades,
                lastPrice, lastTickMillis);
    }

    /** Time of the newest tick or bar fed so far; where a gap-fill after a reconnect must resume from. */
    public long lastFedMillis() {
        return lastFedMillis;
    }

    public TradeLedger ledger() {
        return ledger;
    }

    public BarIndicators lastBar() {
        return lastBar;
    }

    /** The still-forming bar, for a live chart; {@code null} before the first tick of a bucket. */
    public Bar forming() {
        return bars.forming();
    }

    /** Wall-clock millis of the last tick this core finished processing; 0 if none yet. */
    public long lastProcessedMillis() {
        return lastProcessedMillis;
    }

    private static String ist(long millis) {
        return Instant.ofEpochMilli(millis).atZone(IST).toLocalDateTime().toString();
    }

    private static String fmt(double v) {
        return Double.isNaN(v) ? "NaN" : String.format("%.2f", v);
    }
}
