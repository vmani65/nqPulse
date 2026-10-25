package com.nqpulse.strategy.breakout;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.strategy.breakout.afl.AflMath;

/**
 * Layer-1 of the breakout strategy: a stateful, streaming translation of breakout.afl's indicator math.
 * Feed it the operating-timeframe bars (the selected base TF) in ascending time order; each
 * {@link #process(Bar)} returns the {@link BarIndicators} for that bar. One engine instance per run; it is
 * not thread-safe (a single replay/live thread drives it).
 *
 * <p><b>Scope (slices 3a + 3b).</b>
 * <ul>
 *   <li><b>3a — intraday base indicators:</b> day/month bookkeeping, daily-reset VWAP and previous-day
 *       {@code yVWAP}, {@code atrIntraday = ATR(1)}, Wilder {@code ATR(14)}.</li>
 *   <li><b>3b — hourly regime:</b> the bars are rolled into hourly bars ({@link BarAggregator} anchored to
 *       the 09:15 session open, windows {@code [09:15-10:14], [10:15-11:14], …} — AmiBroker's alignment); on each completed hour the chain
 *       {@code ATR(50) → LinearReg(50) → PercentRank(50) = PRBATR → state(±1)} advances. The most recently
 *       completed hour's {@code state}/{@code PRBATR} are applied forward to subsequent base bars as
 *       {@code istate}/{@code iPRBATR} (AmiBroker's TimeFrameExpand, no within-hour look-ahead). {@code len}
 *       is selected from {@code istate}/{@code iPRBATR}, and {@code lvwap = LinearReg(VWAP, len)}.</li>
 *   <li><b>3c — volatility &amp; bands:</b> the bars are also rolled into 15-min bars; {@code HHV/LLV(4)} of
 *       the last four (the current forming one plus the three completed) gives {@code h_hour}/{@code l_hour},
 *       hence {@code pct_hour = 100·(h−l)/mid}. The bands are {@code lvwap ± atrIntraday ± offset}, where the
 *       offset is chosen from the volatility tier {@code pct_hour} falls in. At base=15 the 15-min frame is
 *       the base frame, so this is a plain rolling 4-bar high/low including the current bar (no expand/lag).</li>
 *   <li><b>4 — signals:</b> the bands + OHLC are fed to {@link SignalChain}, which produces the regime, the
 *       frozen breakout levels ({@code iBuy2High}/{@code iShort2Low}), the raw stops, and the de-duplicated
 *       Buy/Sell/Short/Cover signals — all carried on the returned {@link BarIndicators}.</li>
 * </ul>
 *
 * <p><b>Precision / parity.</b> The hourly chain is double precision here. AmiBroker keeps it in float32 and
 * the ULP differences can flip {@code state} on boundary bars (it bit the swing_master port); float32-parity
 * for this chain is the known follow-up to add at the validation gate if the export shows mismatches. The
 * expand-forward timing (clock-hour windows, completed-hour applied forward) is also validated there — it is
 * the single biggest parity risk per the handoff (§11.1).
 */
public final class BreakoutEngine {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int MARKET_OPEN_MINUTE = 9 * 60 + 15;
    private static final int ATR_PERIOD = 14;

    // breakout.afl fixed parameters (Candidate H).
    private static final int PERIODS = 50;
    private static final int LEN1 = 60;
    private static final int LEN2 = 60;
    private static final int LEN3 = 30;
    private static final int LEN4 = 110;
    private static final int VWAP_HISTORY = 200;

    private final BandParams bands;

    private boolean seen;
    private LocalDate prevDate;
    private int prevYearMonth;

    private int barIndex;
    private int barsSoFarToday;
    private long startBar;

    private double vwapSumPv;
    private double vwapSumV;
    private double yVwap = Double.NaN;

    private double prevClose = Double.NaN;
    private int atr14Count;
    private double atr14Sum;
    private double atr14 = Double.NaN;

    private final Deque<Double> vwapHistory;

    private final BarAggregator hourlyBars;
    private float prevHourlyCloseF = Float.NaN;
    private int hAtrCount;
    private double hAtrSum;
    private float hAtrF = Float.NaN;
    private final Deque<Double> hourlyAtrWindow;
    private final Deque<Double> hourlyLrWindow;
    private double currentPrbatr = Double.NaN;
    private double prevPrbatr = Double.NaN;
    private int hourlyState = -1;
    private boolean prbatrValid;
    private double currentHourlyAtr = Double.NaN;
    private double currentHourlyLr = Double.NaN;

    private final BarAggregator fifteenBars;
    private final Deque<Double> completed15Highs;
    private final Deque<Double> completed15Lows;

    private static final int NO_NEW_ENTRY_BEFORE_MINUTE = 9 * 60 + 30;
    private final SignalChain signals;

    private final boolean literalPctHour;

    private final boolean parity;
    private final Deque<Pending> hourBuffer;

    /** Default engine: the intended {@code HHV(H,4)} pct_hour (the owner's corrected strategy), live-causal. */
    public BreakoutEngine() {
        this(false, false);
    }

    /** Live-causal engine with the given pct_hour mode. */
    public BreakoutEngine(boolean literalPctHour) {
        this(literalPctHour, false);
    }

    /**
     * @param literalPctHour when true, reproduce the <i>literal</i> breakout.afl where {@code Highest(4)} is the
     *     constant 4, so {@code pct_hour ≡ 0} and the bands are always tier 1. Use this to validate the engine's
     *     mechanics against an AmiBroker run of the unmodified AFL; leave false for the corrected HHV strategy.
     * @param parity when true, replicate AmiBroker's {@code TimeFrameExpand} (expandLast): the hourly regime
     *     turns over at the hour's own last (:15) bar and is held forward until the next hour's last bar. The
     *     engine buffers the forming hour's base bars and, when the hour closes, emits the closing (:15) bar with
     *     the freshly-computed regime and the earlier bars with the prior hour's regime (see
     *     {@link #processParity}/{@link #flushParity}). When false the engine is live-causal: {@link #process}
     *     can only apply an hour once it has fully closed, i.e. from the <i>next</i> hour's first bar — no
     *     look-ahead. The buckets are identical in both modes; only the turnover bar differs (one base bar).
     */
    public BreakoutEngine(boolean literalPctHour, boolean parity) {
        this(literalPctHour, parity, BandParams.CANDIDATE_H);
    }

    /** Engine with explicit band offsets — the optimizer's entry point (points or percent-of-lvwap mode). */
    public BreakoutEngine(boolean literalPctHour, boolean parity, BandParams bands) {
        this.literalPctHour = literalPctHour;
        this.parity = parity;
        this.bands = bands;
        this.vwapHistory = new ArrayDeque<>();
        this.hourlyBars = new BarAggregator(60, 30);
        this.hourlyAtrWindow = new ArrayDeque<>();
        this.hourlyLrWindow = new ArrayDeque<>();
        this.fifteenBars = new BarAggregator(15);
        this.completed15Highs = new ArrayDeque<>();
        this.completed15Lows = new ArrayDeque<>();
        this.signals = new SignalChain();
        this.hourBuffer = new ArrayDeque<>();
    }

    /**
     * Copy constructor: a deep, independent duplicate of the engine's entire state — VWAP sums and history,
     * ATR chains, hourly regime (including the float32 intermediates), 15-min windows, aggregator buckets,
     * signal-chain latches and the parity hour buffer. Processing a bar on the copy leaves the original
     * untouched; this is what makes {@link #preview} side-effect-free. ({@code Pending} records are immutable,
     * so the hour buffer is copied shallowly.)
     */
    public BreakoutEngine(BreakoutEngine other) {
        this.literalPctHour = other.literalPctHour;
        this.parity = other.parity;
        this.bands = other.bands;
        this.seen = other.seen;
        this.prevDate = other.prevDate;
        this.prevYearMonth = other.prevYearMonth;
        this.barIndex = other.barIndex;
        this.barsSoFarToday = other.barsSoFarToday;
        this.startBar = other.startBar;
        this.vwapSumPv = other.vwapSumPv;
        this.vwapSumV = other.vwapSumV;
        this.yVwap = other.yVwap;
        this.prevClose = other.prevClose;
        this.atr14Count = other.atr14Count;
        this.atr14Sum = other.atr14Sum;
        this.atr14 = other.atr14;
        this.vwapHistory = new ArrayDeque<>(other.vwapHistory);
        this.hourlyBars = new BarAggregator(other.hourlyBars);
        this.prevHourlyCloseF = other.prevHourlyCloseF;
        this.hAtrCount = other.hAtrCount;
        this.hAtrSum = other.hAtrSum;
        this.hAtrF = other.hAtrF;
        this.hourlyAtrWindow = new ArrayDeque<>(other.hourlyAtrWindow);
        this.hourlyLrWindow = new ArrayDeque<>(other.hourlyLrWindow);
        this.currentPrbatr = other.currentPrbatr;
        this.prevPrbatr = other.prevPrbatr;
        this.hourlyState = other.hourlyState;
        this.prbatrValid = other.prbatrValid;
        this.currentHourlyAtr = other.currentHourlyAtr;
        this.currentHourlyLr = other.currentHourlyLr;
        this.fifteenBars = new BarAggregator(other.fifteenBars);
        this.completed15Highs = new ArrayDeque<>(other.completed15Highs);
        this.completed15Lows = new ArrayDeque<>(other.completed15Lows);
        this.signals = new SignalChain(other.signals);
        this.hourBuffer = new ArrayDeque<>(other.hourBuffer);
    }

    /**
     * Live-causal path: updates all state for one bar and returns its indicator snapshot. An hour's regime is
     * applied only once the hour has fully closed (from the next hour's first bar), so there is no look-ahead.
     * Bars must arrive in time order. Only valid on a non-parity engine; a parity engine must use
     * {@link #processParity}/{@link #flushParity}.
     */
    public BarIndicators process(Bar bar) {
        return process(bar, false);
    }

    /**
     * Shared causal evaluation, built on ONE oracle-decoded principle: <b>a period paints on its last bar the
     * moment the period completes — never before.</b> {@code formingHold=false} (committed bar close): the
     * 15-min window includes the bar's own just-completed period, and when the bar is its hour's FINAL slot
     * (:15 on the :30-anchored grid) the hour is complete at that instant, so the regime advances with it and
     * the bar carries its OWN hour — retroactive-looking but fully causal (AmiBroker's array does exactly
     * this; our old rule applied the hour one bar late, which flipped knife-edge crosses at regime turnovers
     * and latched wrong ValueWhen levels for weeks). {@code formingHold=true} ({@link #preview}): the bar is
     * still forming, so BOTH its 15-min period and its hour are incomplete — {@code h_hour}/{@code l_hour}
     * hold the last completed period and the regime stays the last closed hour's (0/1610 oracle misses on
     * hour-final forming snapshots confirm no early paint).
     */
    private BarIndicators process(Bar bar, boolean formingHold) {
        if (parity) {
            throw new IllegalStateException("parity engine: use processParity()/flushParity()");
        }
        Pending p = phase1(bar, formingHold);
        Bar completedHour = hourlyBars.accept(bar);
        if (completedHour != null) {
            advanceHourlyRegime(completedHour);
        }
        if (!formingHold && hourFinalSlot(bar.windowStart())) {
            Bar wholeHour = hourlyBars.flush();
            if (wholeHour != null) {
                advanceHourlyRegime(wholeHour);
            }
        }
        return phase2(p, currentRegime());
    }

    /** True when the bar starting at this epoch-millis is the LAST 15-min slot of its :30-anchored hourly bucket. */
    private static boolean hourFinalSlot(long epochMs) {
        long ist = epochMs + 19_800_000L;
        long hourStart = Math.floorDiv(ist - 1_800_000L, 3_600_000L) * 3_600_000L + 1_800_000L;
        return ist - hourStart == 2_700_000L;
    }

    /**
     * Intrabar preview: evaluates the still-forming operating bar WITHOUT committing anything — the engine is
     * deep-copied ({@link #BreakoutEngine(BreakoutEngine)}) and the copy runs the real evaluation path, so
     * Cross/Flip/ExRem latches, VWAP sums, ATR chains and the hourly regime of THIS engine are untouched.
     * Call it on every tick with the adapter's forming bar to get the oscillating lvwap/bands/levels/signals
     * AmiBroker paints on an incomplete bar; keep calling {@link #process} on bar close for the committed path.
     *
     * <p>Semantics — BOTH oracle-decoded from the per-tick AmiBroker log (16-May-24 + 12-Jan-21, 3.9k
     * snapshots): the hourly regime applied is the last fully-CLOSED hour's (live-causal — AmiBroker never
     * repaints the forming hour, 0/3907 misses vs 2.6k for the partial-hour variant), and the 15-min
     * {@code h_hour}/{@code l_hour} HOLD the last completed period's value ({@code formingHold} — expandLast
     * does not paint a period until it completes). Only valid on a non-parity engine.
     */
    public BarIndicators preview(Bar formingBar) {
        if (parity) {
            throw new IllegalStateException("parity engine: preview is a live-side operation");
        }
        return new BreakoutEngine(this).process(formingBar, true);
    }

    /**
     * Intrabar preview under the ALTERNATIVE hourly semantics: the forming bar is evaluated with the regime
     * advanced by the PARTIAL forming hour (its bars so far, this forming bar included) — how AmiBroker would
     * paint the forming bar if {@code TimeFrameExpand} repaints the current period intrabar. Side-effect-free
     * like {@link #preview} (runs entirely on a deep copy). The tick-log oracle decides which semantics — or
     * which slot-dependent mix — the live chart really uses; the tick differ grades both per snapshot.
     */
    public BarIndicators previewPartialHour(Bar formingBar) {
        if (parity) {
            throw new IllegalStateException("parity engine: preview is a live-side operation");
        }
        BreakoutEngine c = new BreakoutEngine(this);
        Pending p = c.phase1(formingBar, true);
        Bar completedHour = c.hourlyBars.accept(formingBar);
        if (completedHour != null) {
            c.advanceHourlyRegime(completedHour);
        }
        Bar partialHour = c.hourlyBars.flush();
        if (partialHour != null) {
            c.advanceHourlyRegime(partialHour);
        }
        return c.phase2(p, c.currentRegime());
    }

    /**
     * Parity path (AmiBroker expandLast): buffers this bar and, when it opens a new hour, emits the just-closed
     * hour's buffered bars — the hour's last (:15) bar stamped with the regime advanced from that hour, the
     * earlier bars stamped with the prior hour's regime (held forward). Returns the bars that became ready on
     * this call (empty for most bars; the closed hour's batch on a rollover), in time order. Call
     * {@link #flushParity} once at end of stream to drain the final, never-closed hour.
     */
    public List<BarIndicators> processParity(Bar bar) {
        if (!parity) {
            throw new IllegalStateException("live engine: use process()");
        }
        hourBuffer.addLast(phase1(bar, false));
        Bar completedHour = hourlyBars.accept(bar);
        if (completedHour == null) {
            return List.of();
        }
        return emitClosedHour(completedHour, hourBuffer.size() - 1);
    }

    /**
     * Drains the final, never-closed hour at end of stream: its last present bar takes that (partial) hour's
     * regime and the earlier bars the prior hour's, exactly as AmiBroker's expandLast paints the last period.
     */
    public List<BarIndicators> flushParity() {
        if (!parity) {
            throw new IllegalStateException("live engine: use process()");
        }
        if (hourBuffer.isEmpty()) {
            return List.of();
        }
        Bar partial = hourlyBars.flush();
        return emitClosedHour(partial, hourBuffer.size());
    }

    /**
     * Emits the first {@code count} buffered bars (one closed hour's worth) under expandLast: snapshot the prior
     * regime, advance it with the just-closed hour, then stamp the hour's last bar with the fresh regime and the
     * earlier bars with the prior one (held forward). {@code completedHour} may be null (nothing to advance).
     */
    private List<BarIndicators> emitClosedHour(Bar completedHour, int count) {
        Regime prior = currentRegime();
        if (completedHour != null) {
            advanceHourlyRegime(completedHour);
        }
        Regime fresh = currentRegime();
        List<BarIndicators> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Pending p = hourBuffer.pollFirst();
            out.add(phase2(p, i == count - 1 ? fresh : prior));
        }
        return out;
    }

    /**
     * Per-bar intraday work, identical in both modes: day/month bookkeeping, daily-reset VWAP and {@code yVWAP},
     * {@code ATR(1)}/{@code ATR(14)}, and the causal 15-min {@code HHV/LLV(4)} → {@code pct_hour}. Snapshots the
     * VWAP history so {@code lvwap} can be computed later (parity defers it to hour close). Does not touch the
     * hourly regime — that is advanced by the caller so the live/parity timing difference lives in one place.
     */
    private Pending phase1(Bar bar, boolean formingHold) {
        ZonedDateTime time = Instant.ofEpochMilli(bar.windowStart()).atZone(IST);
        LocalDate date = time.toLocalDate();
        int minuteOfDay = time.getHour() * 60 + time.getMinute();
        int yearMonth = time.getYear() * 100 + time.getMonthValue();

        boolean newDay = seen && !date.equals(prevDate);
        boolean newMonth = seen && yearMonth != prevYearMonth;

        if (newDay) {
            if (vwapSumV > 0) {
                yVwap = vwapSumPv / vwapSumV;
            }
            vwapSumPv = 0;
            vwapSumV = 0;
            barsSoFarToday = 0;
        }

        barsSoFarToday++;
        if (minuteOfDay == MARKET_OPEN_MINUTE) {
            startBar = barIndex;
        }

        double average = (bar.high() + bar.low() + bar.close()) / 3.0;
        vwapSumPv += average * bar.volume();
        vwapSumV += bar.volume();
        double vwap = vwapSumV > 0 ? vwapSumPv / vwapSumV : Double.NaN;
        pushBounded(vwapHistory, vwap, VWAP_HISTORY);

        double atrIntraday = AflMath.trueRange(bar.high(), bar.low(), prevClose);
        atr14Count++;
        if (atr14Count <= ATR_PERIOD) {
            atr14Sum += atrIntraday;
            if (atr14Count == ATR_PERIOD) {
                atr14 = atr14Sum / ATR_PERIOD;
            }
        } else {
            atr14 = (atr14 * (ATR_PERIOD - 1) + atrIntraday) / ATR_PERIOD;
        }

        double hHour;
        double lHour;
        double pctHour;
        if (literalPctHour) {
            hHour = 4.0;
            lHour = 4.0;
            pctHour = 0.0;
        } else {
            Bar completed15 = fifteenBars.accept(bar);
            if (completed15 != null) {
                pushBounded(completed15Highs, completed15.high(), 4);
                pushBounded(completed15Lows, completed15.low(), 4);
            }
            if (formingHold) {
                hHour = AflMath.hhv(toArray(completed15Highs), 4);
                lHour = AflMath.llv(toArray(completed15Lows), 4);
            } else {
                Bar forming15 = fifteenBars.forming();
                hHour = AflMath.hhv(withForming(completed15Highs, forming15.high()), 4);
                lHour = AflMath.llv(withForming(completed15Lows, forming15.low()), 4);
            }
            pctHour = Double.isNaN(hHour)
                    ? Double.NaN
                    : 100.0 * (hHour - lHour) / Math.max(1e-10, (hHour + lHour) * 0.5);
        }

        boolean avoidOpen = minuteOfDay < NO_NEW_ENTRY_BEFORE_MINUTE;
        Pending pending = new Pending(
                bar.windowStart() / 1000,
                bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(),
                newDay, newMonth, barsSoFarToday, startBar,
                vwap, yVwap, atrIntraday, atr14,
                hHour, lHour, pctHour, avoidOpen, toArray(vwapHistory));

        prevClose = bar.close();
        prevDate = date;
        prevYearMonth = yearMonth;
        seen = true;
        barIndex++;
        return pending;
    }

    /**
     * Regime-dependent work, run once the regime to apply is known: from the given {@link Regime} it derives
     * {@code istate}/{@code iPRBATR}, selects {@code len}, computes {@code lvwap} from the bar's VWAP snapshot,
     * the volatility bands, and the signal cascade. Passing the regime in (rather than reading instance state)
     * is what lets parity stamp a hour's last bar with the fresh regime and its earlier bars with the prior one.
     */
    private BarIndicators phase2(Pending p, Regime r) {
        int istate = r.valid() ? r.state() : -1;
        double iPrbatr = r.valid() ? r.prbatr() : Double.NaN;
        int len = selectLen(r.valid(), istate, iPrbatr);
        double lvwap = AflMath.linearRegEndpointFloat(p.vwapWindow(), len);
        double upper = lvwap + p.atrIntraday() + bands.upperOffset(p.pctHour(), lvwap);
        double lower = lvwap - p.atrIntraday() - bands.lowerOffset(p.pctHour(), lvwap);

        SignalChain.Result sig = signals.process(
                p.open(), p.high(), p.low(), p.close(), upper, lower, p.atr14(), p.newDay(), p.avoidOpen());

        return new BarIndicators(
                p.timeSeconds(),
                p.open(), p.high(), p.low(), p.close(), p.volume(),
                p.newDay(), p.newMonth(), p.barsSoFarToday(), p.startBar(),
                p.vwap(), p.yVwap(), p.atrIntraday(), p.atr14(),
                r.hourlyAtr(), r.hourlyLr(),
                istate, iPrbatr, len, lvwap,
                p.hHour(), p.lHour(), p.pctHour(), upper, lower,
                sig.iBuy(), sig.iBuy2(), sig.iShort2(),
                sig.iBuyPos(), sig.iShortPos(), sig.iBuy2High(), sig.iShort2Low(),
                sig.stopLong(), sig.stopShort(), sig.buy(), sig.sell(), sig.shortSignal(), sig.cover());
    }

    /** Snapshot of the hourly regime as expanded onto a base bar: validity, state, PRBATR, and the hourly ATR/LR. */
    private record Regime(boolean valid, int state, double prbatr, double hourlyAtr, double hourlyLr) {
    }

    /** The current hourly regime (after any advance this call), captured so parity can hold the prior one forward. */
    private Regime currentRegime() {
        return new Regime(prbatrValid, hourlyState, currentPrbatr, currentHourlyAtr, currentHourlyLr);
    }

    /**
     * One bar's intraday outputs, captured in {@link #phase1} and finished in {@link #phase2}. In parity mode it
     * waits in the hour buffer until its hour closes; {@code vwapWindow} is the VWAP-history snapshot taken at
     * this bar so {@code lvwap = LinearReg(VWAP, len)} is computed against the right history even when deferred.
     */
    private record Pending(
            long timeSeconds,
            double open,
            double high,
            double low,
            double close,
            long volume,
            boolean newDay,
            boolean newMonth,
            int barsSoFarToday,
            long startBar,
            double vwap,
            double yVwap,
            double atrIntraday,
            double atr14,
            double hHour,
            double lHour,
            double pctHour,
            boolean avoidOpen,
            double[] vwapWindow) {
    }

    /**
     * Advances the hourly regime by one completed clock-hour bar: Wilder {@code ATR(50)} (seeded with the
     * average of the first 50 hourly true ranges), then {@code LinearReg(50)} of that ATR, then
     * {@code PercentRank(50)} of the LinearReg = PRBATR, then {@code state = +1} if PRBATR rose or is ≥ 100
     * else {@code -1}. Each stage no-ops until it has enough history, so the regime only becomes valid once
     * roughly {@code 2*PERIODS} hourly bars have accumulated.
     */
    private void advanceHourlyRegime(Bar hour) {
        float high = (float) hour.high();
        float low = (float) hour.low();
        float close = (float) hour.close();
        float tr;
        if (Float.isNaN(prevHourlyCloseF)) {
            tr = high - low;
        } else {
            tr = Math.max(high - low, Math.max(Math.abs(high - prevHourlyCloseF), Math.abs(low - prevHourlyCloseF)));
        }
        prevHourlyCloseF = close;

        hAtrCount++;
        if (hAtrCount <= PERIODS) {
            hAtrSum += tr;
            if (hAtrCount == PERIODS) {
                hAtrF = (float) (hAtrSum / PERIODS);
            } else {
                return;
            }
        } else {
            hAtrF = (float) (((double) hAtrF * (PERIODS - 1) + tr) / PERIODS);
        }
        currentHourlyAtr = hAtrF;

        pushBounded(hourlyAtrWindow, hAtrF, PERIODS);
        if (hourlyAtrWindow.size() < PERIODS) {
            return;
        }
        double lr = AflMath.linearRegEndpointFloat(toArray(hourlyAtrWindow), PERIODS);
        if (Double.isNaN(lr)) {
            return;
        }
        currentHourlyLr = lr;

        pushBounded(hourlyLrWindow, lr, PERIODS + 1);
        if (hourlyLrWindow.size() < PERIODS + 1) {
            return;
        }
        double prbatr = AflMath.percentRankFloat(toArray(hourlyLrWindow), PERIODS);
        if (Double.isNaN(prbatr)) {
            return;
        }

        prevPrbatr = currentPrbatr;
        currentPrbatr = prbatr;
        hourlyState = (prbatr > prevPrbatr || prbatr >= 100.0) ? 1 : -1;
        prbatrValid = true;
    }

    /**
     * AFL: {@code len = IIf(istate==-1 AND iPRBATR==0, len1, IIf(istate==-1 AND iPRBATR!=0, len2,
     * IIf(istate==1 AND iPRBATR==100, len3, len4)))}. While the regime is still warming up ({@code regimeValid}
     * false → PRBATR null) the comparisons are all false in AFL, so it falls through to {@code len4}.
     */
    private int selectLen(boolean regimeValid, int istate, double iPrbatr) {
        if (!regimeValid) {
            return LEN4;
        }
        if (istate == -1 && iPrbatr == 0.0) {
            return LEN1;
        }
        if (istate == -1) {
            return LEN2;
        }
        if (istate == 1 && iPrbatr == 100.0) {
            return LEN3;
        }
        return LEN4;
    }

    /** Builds the window of recent 15-min highs/lows for {@code HHV/LLV(4)}: the last completed bars plus the forming one. */
    private static double[] withForming(Deque<Double> completed, double formingValue) {
        double[] out = new double[completed.size() + 1];
        int i = 0;
        for (double v : completed) {
            out[i++] = v;
        }
        out[i] = formingValue;
        return out;
    }

    private static void pushBounded(Deque<Double> window, double value, int max) {
        window.addLast(value);
        if (window.size() > max) {
            window.removeFirst();
        }
    }

    private static double[] toArray(Deque<Double> window) {
        double[] out = new double[window.size()];
        int i = 0;
        for (double v : window) {
            out[i++] = v;
        }
        return out;
    }
}
