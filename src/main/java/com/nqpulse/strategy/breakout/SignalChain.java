package com.nqpulse.strategy.breakout;

import com.nqpulse.strategy.breakout.afl.AflSeries;

/**
 * The breakout.afl signal stage: turns each bar's bands + OHLC into the regime, the frozen breakout levels,
 * and the de-duplicated Buy/Short/Sell/Cover signals. It is a faithful, in-order translation of the AFL
 * built entirely on the tested {@link AflSeries} primitives, kept separate from {@link BreakoutEngine}'s
 * indicator math so the signal logic can be unit-tested with controlled band/price inputs. Stateful and
 * streaming — one instance per run, fed one bar per {@link #process}.
 *
 * <p>The AFL chain, step for step:
 * <pre>
 *   iBuy   = BarsSince(Cross(lower, Low)) &gt; BarsSince(Cross(C, upper))   ; iShort = !iBuy
 *   iBuyPos/iShortPos = Flip(...)                                          ; latched regime
 *   iBuy2  = Ref(iShortPos,-1) AND iBuyPos                                 ; the short→long flip bar
 *   iBuy2High  = newday ? Max(Open, ValueWhen(iBuy2,H)) : ValueWhen(iBuy2,H)   ; frozen long level
 *   Buy    = iBuyPos AND H &gt; iBuy2High AND !avoidOpen
 *   StopLong = L &lt;= ValueWhen(Buy, iBuy2High) - ATR(14)*1
 *   Sell   = Short OR StopLong   ; then ExRem twice over Buy/Sell/Short/Cover
 * </pre>
 * (Short/iShort2Low/StopShort/Cover are the mirror image.) AFL's price assignments are intentionally
 * dropped — Layer 2 fills from ticks, not from these levels.
 */
public final class SignalChain {

    private static final double SL_ATR = 1.0;

    private final AflSeries.Cross crossLower;
    private final AflSeries.Cross crossUpper;
    private final AflSeries.BarsSince barsSinceLower;
    private final AflSeries.BarsSince barsSinceUpper;
    private final AflSeries.Flip iBuyPosFlip;
    private final AflSeries.Flip iShortPosFlip;
    private final AflSeries.Ref<Boolean> iShortPosRef;
    private final AflSeries.Ref<Boolean> iBuyPosRef;
    private final AflSeries.ValueWhen iBuy2HighWhen;
    private final AflSeries.ValueWhen iShort2LowWhen;
    private final AflSeries.ValueWhen buyStopRefWhen;
    private final AflSeries.ValueWhen shortStopRefWhen;
    private final AflSeries.ExRem buyExRem1;
    private final AflSeries.ExRem sellExRem1;
    private final AflSeries.ExRem shortExRem1;
    private final AflSeries.ExRem coverExRem1;
    private final AflSeries.ExRem buyExRem2;
    private final AflSeries.ExRem sellExRem2;
    private final AflSeries.ExRem shortExRem2;
    private final AflSeries.ExRem coverExRem2;

    /** Fresh chain with every operator at its AFL start-of-data state. */
    public SignalChain() {
        crossLower = new AflSeries.Cross();
        crossUpper = new AflSeries.Cross();
        barsSinceLower = new AflSeries.BarsSince();
        barsSinceUpper = new AflSeries.BarsSince();
        iBuyPosFlip = new AflSeries.Flip();
        iShortPosFlip = new AflSeries.Flip();
        iShortPosRef = new AflSeries.Ref<>();
        iBuyPosRef = new AflSeries.Ref<>();
        iBuy2HighWhen = new AflSeries.ValueWhen();
        iShort2LowWhen = new AflSeries.ValueWhen();
        buyStopRefWhen = new AflSeries.ValueWhen();
        shortStopRefWhen = new AflSeries.ValueWhen();
        buyExRem1 = new AflSeries.ExRem();
        sellExRem1 = new AflSeries.ExRem();
        shortExRem1 = new AflSeries.ExRem();
        coverExRem1 = new AflSeries.ExRem();
        buyExRem2 = new AflSeries.ExRem();
        sellExRem2 = new AflSeries.ExRem();
        shortExRem2 = new AflSeries.ExRem();
        coverExRem2 = new AflSeries.ExRem();
    }

    /** Copy constructor: duplicates every operator's latch state so a preview can run the chain on a throwaway copy. */
    public SignalChain(SignalChain other) {
        crossLower = new AflSeries.Cross(other.crossLower);
        crossUpper = new AflSeries.Cross(other.crossUpper);
        barsSinceLower = new AflSeries.BarsSince(other.barsSinceLower);
        barsSinceUpper = new AflSeries.BarsSince(other.barsSinceUpper);
        iBuyPosFlip = new AflSeries.Flip(other.iBuyPosFlip);
        iShortPosFlip = new AflSeries.Flip(other.iShortPosFlip);
        iShortPosRef = new AflSeries.Ref<>(other.iShortPosRef);
        iBuyPosRef = new AflSeries.Ref<>(other.iBuyPosRef);
        iBuy2HighWhen = new AflSeries.ValueWhen(other.iBuy2HighWhen);
        iShort2LowWhen = new AflSeries.ValueWhen(other.iShort2LowWhen);
        buyStopRefWhen = new AflSeries.ValueWhen(other.buyStopRefWhen);
        shortStopRefWhen = new AflSeries.ValueWhen(other.shortStopRefWhen);
        buyExRem1 = new AflSeries.ExRem(other.buyExRem1);
        sellExRem1 = new AflSeries.ExRem(other.sellExRem1);
        shortExRem1 = new AflSeries.ExRem(other.shortExRem1);
        coverExRem1 = new AflSeries.ExRem(other.coverExRem1);
        buyExRem2 = new AflSeries.ExRem(other.buyExRem2);
        sellExRem2 = new AflSeries.ExRem(other.sellExRem2);
        shortExRem2 = new AflSeries.ExRem(other.shortExRem2);
        coverExRem2 = new AflSeries.ExRem(other.coverExRem2);
    }

    /** Runs one bar through the chain and returns its regime, frozen levels, raw stops and final signals. */
    public Result process(double open, double high, double low, double close,
                          double upper, double lower, double atr14, boolean newDay, boolean avoidOpen) {
        boolean crossedLower = crossLower.update(lower, low);
        boolean crossedUpper = crossUpper.update(close, upper);
        long barsSinceLow = barsSinceLower.update(crossedLower);
        long barsSinceUp = barsSinceUpper.update(crossedUpper);
        boolean iBuy = barsSinceLow > barsSinceUp;
        boolean iShort = !iBuy;
        boolean iBuyPos = iBuyPosFlip.update(iBuy, iShort);
        boolean iShortPos = iShortPosFlip.update(iShort, iBuy);

        Boolean prevIShortPos = iShortPosRef.update(iShortPos);
        Boolean prevIBuyPos = iBuyPosRef.update(iBuyPos);
        boolean iBuy2 = Boolean.TRUE.equals(prevIShortPos) && iBuyPos;
        boolean iShort2 = Boolean.TRUE.equals(prevIBuyPos) && iShortPos;

        double valueWhenBuy2High = iBuy2HighWhen.update(iBuy2, high);
        double valueWhenShort2Low = iShort2LowWhen.update(iShort2, low);
        double iBuy2High = Double.isNaN(valueWhenBuy2High)
                ? Double.NaN
                : (newDay ? Math.max(open, valueWhenBuy2High) : valueWhenBuy2High);
        double iShort2Low = Double.isNaN(valueWhenShort2Low)
                ? Double.NaN
                : (newDay ? Math.min(open, valueWhenShort2Low) : valueWhenShort2Low);

        boolean buyRaw = iBuyPos && !Double.isNaN(iBuy2High) && high > iBuy2High && !avoidOpen;
        boolean shortRaw = iShortPos && !Double.isNaN(iShort2Low) && low < iShort2Low && !avoidOpen;

        double buyRef = buyStopRefWhen.update(buyRaw, iBuy2High);
        double shortRef = shortStopRefWhen.update(shortRaw, iShort2Low);
        boolean stopLong = !Double.isNaN(buyRef) && !Double.isNaN(atr14) && low <= buyRef - atr14 * SL_ATR;
        boolean stopShort = !Double.isNaN(shortRef) && !Double.isNaN(atr14) && high >= shortRef + atr14 * SL_ATR;

        boolean sellStage = shortRaw || stopLong;
        boolean coverStage = buyRaw || stopShort;

        boolean buy1 = buyExRem1.update(buyRaw, sellStage);
        boolean sell1 = sellExRem1.update(sellStage, buy1);
        boolean short1 = shortExRem1.update(shortRaw, coverStage);
        boolean cover1 = coverExRem1.update(coverStage, short1);

        boolean buy = buyExRem2.update(buy1, sell1);
        boolean sell = sellExRem2.update(sell1, buy);
        boolean shortSignal = shortExRem2.update(short1, cover1);
        boolean cover = coverExRem2.update(cover1, shortSignal);

        return new Result(iBuy, iBuy2, iShort2,
                iBuyPos, iShortPos, iBuy2High, iShort2Low, stopLong, stopShort, buy, sell, shortSignal, cover);
    }

    /**
     * One bar's signal-stage output: the raw regime comparison ({@code iBuy}) and flip events
     * ({@code iBuy2}/{@code iShort2}) exposed for the divergence hunt, then the latched regime, frozen entry
     * levels, raw stop conditions and final signals.
     */
    public record Result(
            boolean iBuy,
            boolean iBuy2,
            boolean iShort2,
            boolean iBuyPos,
            boolean iShortPos,
            double iBuy2High,
            double iShort2Low,
            boolean stopLong,
            boolean stopShort,
            boolean buy,
            boolean sell,
            boolean shortSignal,
            boolean cover
    ) {
    }
}
