package com.nqpulse.validation;

/**
 * One round-trip trade, used both for the AmiBroker reference and for our engine's paired signals.
 * {@code entrySec}/{@code exitSec} are epoch seconds of the entry/exit bars. {@code entryPrice} is the
 * breakout level the trade entered at (AmiBroker fills entries there; our engine's {@code iBuy2High}/
 * {@code iShort2Low}). {@code exitPrice} is {@code NaN} for our engine (real fills are Layer 2; here we
 * only validate entry level + entry/exit timing against AmiBroker).
 */
public record AmiTrade(
        boolean isLong,
        long entrySec,
        double entryPrice,
        long exitSec,
        double exitPrice
) {
}
