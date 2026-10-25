package com.nqpulse.strategy.breakout.exec;

/**
 * A resting stop order in the Layer-2 tick matcher. It triggers when the traded price reaches its
 * {@code trigger} from the correct side: a {@code BUY} stop fires on price rising to or through the trigger
 * (a long breakout entry, or a short position's protective buy-stop), a {@code SELL} stop fires on price
 * falling to or through it (a short breakout entry, or a long's protective sell-stop). {@code id} names the
 * order's role (e.g. "entry", "stop") so the order book can replace or cancel it by role.
 *
 * <p>Crucially the fill price is <i>not</i> the trigger — it is the price of the first tick that crosses it
 * (see {@link OrderBook}). That is what makes Layer 2 honest: a tick that gaps past the level fills at the
 * gapped price, not at the better level AmiBroker assumes its stop got.
 */
public record StopOrder(String id, Side side, double trigger) {

    /** Which way the price must move to trigger the stop. */
    public enum Side {
        BUY,
        SELL
    }

    /** True when {@code price} has reached the trigger from the order's side (BUY: at/above; SELL: at/below). */
    public boolean triggeredBy(double price) {
        return side == Side.BUY ? price >= trigger : price <= trigger;
    }
}
