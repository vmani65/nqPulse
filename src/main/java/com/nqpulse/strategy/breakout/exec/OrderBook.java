package com.nqpulse.strategy.breakout.exec;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.nqpulse.strategy.breakout.IstTime;

/**
 * The Layer-2 tick matcher: a small set of resting {@link StopOrder}s keyed by role ({@code id}), matched
 * against the live tick stream. Each {@link #onTick} checks every resting order and fills those the tick
 * triggers, removing them so each fills at most once. Orders are keyed by role, so re-arming a role each bar
 * is a {@link #place} that overwrites the prior one.
 *
 * <p><b>Fill price.</b> When the market crosses a level <i>continuously within a session</i>, the stop fills
 * AT its trigger (a liquid market trades through every price; the discrete tick that happens to be a couple
 * points past the level is not the realistic fill). The realistic exception is a <i>session gap</i> — the
 * first tick of a new day opens beyond the level, or the level is already passed when the order becomes active
 * — where the fill is the actual (gapped/market) tick price. This matches live execution: intraday fills land
 * on the level ±a tick; only overnight gaps slip.
 *
 * <p>This is the mechanical core of Layer 2: deciding <i>which</i> orders to rest is the position manager's
 * job. Single-threaded; driven by one replay/live thread. The no-fill path (almost every tick) allocates
 * nothing: the fill list is created only when an order actually triggers.
 */
public final class OrderBook {

    private final Map<String, StopOrder> resting = new LinkedHashMap<>();
    private double prevPrice = Double.NaN;
    private long prevDay = Long.MIN_VALUE;
    private boolean seen;

    /** A resting order hit by a tick, recorded at the fill price (its trigger, or the tick price on a gap) and the tick's time. */
    public record Fill(StopOrder order, long timeMillis, double price) {
    }

    /** Rests an order, replacing any existing order with the same role id. */
    public void place(StopOrder order) {
        resting.put(order.id(), order);
    }

    /** Cancels the resting order with this role id, if any. */
    public void cancel(String id) {
        resting.remove(id);
    }

    /** Cancels all resting orders. */
    public void clear() {
        resting.clear();
    }

    /** True if a resting order with this role id is currently armed. */
    public boolean has(String id) {
        return resting.containsKey(id);
    }

    /**
     * Applies one tick: fills every resting order the tick triggers and removes them so they cannot fill twice.
     * A continuous intraday cross (same session, the previous tick on the correct side of the trigger) fills at
     * the trigger; otherwise — a session gap or the price already past the trigger — it fills at the tick price.
     * Returns the fills in stable (insertion) order; an empty immutable list when nothing triggers.
     */
    public List<Fill> onTick(long timeMillis, double price) {
        long day = IstTime.epochDay(timeMillis);
        boolean sameSession = seen && day == prevDay;
        List<Fill> fills = null;
        if (!resting.isEmpty()) {
            Iterator<StopOrder> it = resting.values().iterator();
            while (it.hasNext()) {
                StopOrder order = it.next();
                if (order.triggeredBy(price)) {
                    if (fills == null) {
                        fills = new ArrayList<>(2);
                    }
                    fills.add(new Fill(order, timeMillis, fillPrice(order, price, sameSession)));
                    it.remove();
                }
            }
        }
        prevPrice = price;
        prevDay = day;
        seen = true;
        return fills == null ? List.of() : fills;
    }

    /**
     * The realistic fill price: the trigger when the previous tick was on the correct side within the same
     * session (the market crossed the level continuously), else the tick price (a gap opened past the level,
     * or the price was already beyond the trigger when the order became active — a market fill).
     */
    private double fillPrice(StopOrder order, double price, boolean sameSession) {
        boolean continuousCross = sameSession
                && (order.side() == StopOrder.Side.BUY ? prevPrice < order.trigger() : prevPrice > order.trigger());
        return continuousCross ? order.trigger() : price;
    }
}
