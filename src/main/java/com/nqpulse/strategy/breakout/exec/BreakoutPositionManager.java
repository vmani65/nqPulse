package com.nqpulse.strategy.breakout.exec;

import java.util.List;
import java.util.Optional;

import com.nqpulse.strategy.breakout.exec.StopOrder.Side;

/**
 * Layer-2 position lifecycle for the breakout strategy, driven by ticks through an {@link OrderBook}. Each
 * closed bar re-arms the resting orders from that bar's regime and levels ({@link #onBarClose}); each tick is
 * matched against them ({@link #onTick}). While flat it rests the active-regime entry stop (a BUY stop at the
 * long breakout level {@code iBuy2High}, or a SELL stop at the short level {@code iShort2Low}); once in a
 * position it rests the protective stop at {@code entryLevel ∓ ATR(14)·mult}. Fills take the REAL tick price,
 * so both the entry and the stop exit are honestly priced (a gap fills at the gapped price).
 *
 * <p><b>Stop-and-reverse.</b> Per breakout.afl ({@code Sell = Short} / {@code Cover = Buy}), once Layer-1's
 * regime has flipped against an open position the opposite breakout level both closes it and opens the reverse
 * at the same tick. So while long with the regime now short it also rests a reverse SELL stop at
 * {@code iShort2Low} (and the mirror for short); whichever level the price reaches first wins. The reverse is
 * an entry, so it is gated by {@code entriesAllowed} (the pre-09:30 filter) while the protective stop is not.
 *
 * <p>The protective stop's level uses the entry's frozen breakout level minus the <i>current</i> bar's
 * ATR(14) (matching {@code ValueWhen(Buy, iBuy2High) - ATR(14)·StopLossATR}), so it re-arms each bar as
 * ATR(14) moves. The ATR(14) applied intrabar (before the entry bar closes) is the last bar-close value;
 * choosing parity-vs-live ATR timing is the wiring slice's job. Single-threaded.
 */
public final class BreakoutPositionManager {

    private static final String ENTRY = "entry";
    private static final String STOP = "stop";
    private static final String REVERSE = "reverse";

    /** Position the manager is currently holding. */
    public enum Position {
        FLAT,
        LONG,
        SHORT
    }

    /**
     * The just-closed bar's Layer-1 inputs used to re-arm orders: which regime is active, the two frozen
     * breakout levels, the current ATR(14) for the protective stop, and whether entries are allowed (the
     * pre-09:30 opening-volatility filter blocks entries but never exits).
     */
    public record Plan(boolean longRegime, double buyLevel, double shortLevel, double atr14, boolean entriesAllowed) {
    }

    private final OrderBook book = new OrderBook();
    private final double stopLossAtrMult;

    private Position position = Position.FLAT;
    private long entryMillis;
    private double entryPrice;
    private double entryLevel;
    private double currentAtr14 = Double.NaN;

    public BreakoutPositionManager(double stopLossAtrMult) {
        this.stopLossAtrMult = stopLossAtrMult;
    }

    public Position position() {
        return position;
    }

    /** Real fill price of the open position's entry; meaningful only while not flat. */
    public double entryPrice() {
        return entryPrice;
    }

    /** Re-arms the resting orders for the next bar from the just-closed bar's regime and levels. */
    public void onBarClose(Plan plan) {
        currentAtr14 = plan.atr14();
        book.clear();
        if (position == Position.FLAT) {
            if (plan.entriesAllowed()) {
                book.place(plan.longRegime()
                        ? new StopOrder(ENTRY, Side.BUY, plan.buyLevel())
                        : new StopOrder(ENTRY, Side.SELL, plan.shortLevel()));
            }
        } else {
            placeProtectiveStop();
            if (plan.entriesAllowed()) {
                if (position == Position.LONG && !plan.longRegime()) {
                    book.place(new StopOrder(REVERSE, Side.SELL, plan.shortLevel()));
                } else if (position == Position.SHORT && plan.longRegime()) {
                    book.place(new StopOrder(REVERSE, Side.BUY, plan.buyLevel()));
                }
            }
        }
    }

    /**
     * Applies one tick; returns a completed {@link Trade} if it closed the position (protective stop or
     * reverse), else empty. While flat the only resting order is the entry; in a position the protective stop
     * and reverse may both trigger on one tick, so the exit the price path reaches first is chosen — the
     * higher SELL level for a long, the lower BUY level for a short — and the other is discarded.
     */
    public Optional<Trade> onTick(long timeMillis, double price) {
        List<OrderBook.Fill> fills = book.onTick(timeMillis, price);
        if (fills.isEmpty()) {
            return Optional.empty();
        }
        if (position == Position.FLAT) {
            for (OrderBook.Fill fill : fills) {
                openPosition(fill.order().side(), fill.timeMillis(), fill.price(), fill.order().trigger());
            }
            return Optional.empty();
        }
        OrderBook.Fill exit = firstTouchedExit(fills);
        return Optional.of(applyExit(exit, exit.timeMillis(), exit.price()));
    }

    /** The exit the price path reaches first: highest-trigger SELL when long, lowest-trigger BUY when short. */
    private OrderBook.Fill firstTouchedExit(List<OrderBook.Fill> fills) {
        OrderBook.Fill first = fills.get(0);
        for (OrderBook.Fill fill : fills) {
            boolean closerForLong = position == Position.LONG && fill.order().trigger() > first.order().trigger();
            boolean closerForShort = position == Position.SHORT && fill.order().trigger() < first.order().trigger();
            if (closerForLong || closerForShort) {
                first = fill;
            }
        }
        return first;
    }

    /** Closes the position at the tick price; on a reverse, immediately opens the opposite at the same price. */
    private Trade applyExit(OrderBook.Fill exit, long exitMillis, double exitPrice) {
        boolean wasLong = position == Position.LONG;
        Trade.ExitReason reason = REVERSE.equals(exit.order().id())
                ? Trade.ExitReason.REVERSE
                : Trade.ExitReason.STOP;
        Trade trade = new Trade(wasLong, entryMillis, entryPrice, entryLevel,
                exitMillis, exitPrice, exit.order().trigger(), reason);
        position = Position.FLAT;
        book.clear();
        if (reason == Trade.ExitReason.REVERSE) {
            openPosition(exit.order().side(), exitMillis, exitPrice, exit.order().trigger());
        }
        return trade;
    }

    /** Enters a position at the filling tick's price, freezing the entry level, and arms its protective stop. */
    private void openPosition(Side side, long timeMillis, double price, double level) {
        position = side == Side.BUY ? Position.LONG : Position.SHORT;
        entryMillis = timeMillis;
        entryPrice = price;
        entryLevel = level;
        book.clear();
        placeProtectiveStop();
    }

    /** Rests the protective stop for the current position at {@code entryLevel ∓ ATR(14)·mult}. */
    private void placeProtectiveStop() {
        double offset = currentAtr14 * stopLossAtrMult;
        if (position == Position.LONG) {
            book.place(new StopOrder(STOP, Side.SELL, entryLevel - offset));
        } else if (position == Position.SHORT) {
            book.place(new StopOrder(STOP, Side.BUY, entryLevel + offset));
        }
    }
}
