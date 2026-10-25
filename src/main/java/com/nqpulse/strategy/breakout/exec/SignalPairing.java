package com.nqpulse.strategy.breakout.exec;

import java.util.ArrayList;
import java.util.List;

import com.nqpulse.strategy.breakout.BarIndicators;

/**
 * Pairs the engine's per-bar {@code Buy/Sell/Short/Cover} signals into round-trip trades priced at the order
 * LEVELS — exactly AmiBroker's fill method for breakout.afl: entries at {@code BuyPrice = iBuy2High} /
 * {@code ShortPrice = iShort2Low}, and exits at {@code SellPrice = ShortPrice = ValueWhen(Short, iShort2Low)} /
 * {@code CoverPrice = BuyPrice = ValueWhen(Buy, iBuy2High)}. Fed the engine's output in time order (the same
 * ExRem'd signals AmiBroker uses), this is the faithful reproduction of the AmiBroker trade list — no ticks,
 * no slippage. Exits are taken before entries on a bar, so a stop-and-reverse closes and reopens at one level.
 * Single-threaded.
 */
public final class SignalPairing {

    /** One round-trip trade at AmiBroker-style level prices. */
    public record Round(boolean isLong, long entrySec, double entryPrice, long exitSec, double exitPrice) {
    }

    private final List<Round> trades = new ArrayList<>();
    private boolean inLong;
    private boolean inShort;
    private long longEntrySec;
    private double longEntryPrice;
    private long shortEntrySec;
    private double shortEntryPrice;
    private double lastShortLevel = Double.NaN;
    private double lastBuyLevel = Double.NaN;

    public List<Round> trades() {
        return trades;
    }

    /**
     * Applies one bar's signals. {@code lastShortLevel}/{@code lastBuyLevel} track {@code ValueWhen(Short, ...)}
     * / {@code ValueWhen(Buy, ...)} and are updated first, so a reversal bar (sell+short, or cover+buy) exits
     * and re-enters at the same level. A pure protective-stop exit uses the most recent (held) opposite level,
     * matching AmiBroker's {@code SellPrice = ShortPrice}.
     */
    public void onBar(BarIndicators ind) {
        long sec = ind.timeSeconds();
        if (ind.shortSignal()) {
            lastShortLevel = ind.iShort2Low();
        }
        if (ind.buy()) {
            lastBuyLevel = ind.iBuy2High();
        }
        if (inLong && ind.sell()) {
            trades.add(new Round(true, longEntrySec, longEntryPrice, sec, lastShortLevel));
            inLong = false;
        }
        if (inShort && ind.cover()) {
            trades.add(new Round(false, shortEntrySec, shortEntryPrice, sec, lastBuyLevel));
            inShort = false;
        }
        if (!inLong && ind.buy()) {
            inLong = true;
            longEntrySec = sec;
            longEntryPrice = ind.iBuy2High();
        }
        if (!inShort && ind.shortSignal()) {
            inShort = true;
            shortEntrySec = sec;
            shortEntryPrice = ind.iShort2Low();
        }
    }
}
