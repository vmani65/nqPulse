package com.nqpulse.strategy.backtest.swingmaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * Stateful implementation of the Swing AFL strategy.
 *
 * AFL formula mapping:
 *   atrIntraday = ATR(1)          → TR of current bar vs previous bar close (timeframe of input)
 *   ATR14       = ATR(14)         → Wilder 14-period ATR on input bar timeframe
 *   lvwap       = LinearReg(VWAP, len)   → LR of VWAP over `len` bars (input timeframe)
 *   upper/lower computed per bar using live atrIntraday + lvwap
 *   Cross detection (iBuyPos) evaluated on every bar
 *   istate defaults to -1 (AFL: state=-1 when PRBATR is null/insufficient history)
 */
public class SwingSignalEngine {

    private static final Logger log = LoggerFactory.getLogger(SwingSignalEngine.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    // ── Strategy constants (instance fields — set from StrategyParams) ────────
    private final int    PERIODS;
    private final double UA, UB, UC, UD;
    private final double LA, LB, LC, LD;
    private final int    LEN1, LEN2, LEN3, LEN4;
    private final double VOL_T1, VOL_T2, VOL_T3;
    private final double SL_ATR;
    private static final int  HOURLY_BUF    = 500;
    private static final long IST_OFFSET_MS = 19_800_000L;

    /** No-arg constructor — uses the AFL default params. */
    public SwingSignalEngine() {
        this(StrategyParams.DEFAULT);
    }

    /** Used by the backtest optimizer to create isolated engine instances. */
    public SwingSignalEngine(StrategyParams p) {
        PERIODS = p.periods();
        UA = p.ua(); UB = p.ub(); UC = p.uc(); UD = p.ud();
        LA = p.la(); LB = p.lb(); LC = p.lc(); LD = p.ld();
        LEN1 = p.len1(); LEN2 = p.len2(); LEN3 = p.len3(); LEN4 = p.len4();
        VOL_T1 = p.volT1(); VOL_T2 = p.volT2(); VOL_T3 = p.volT3();
        SL_ATR = p.slAtr();
    }

    // ── Bar counter ───────────────────────────────────────────────────────────
    private int barIndex = 0;

    // ── Intraday accumulators ─────────────────────────────────────────────────
    private double vwapSumPV      = 0;
    private double vwapSumV       = 0;
    private int    prevIstDay     = -1;    // epoch day in IST (replaces String currentDay)
    private String currentMonth   = null;  // only needed for logging
    private double prevDayVwap    = 0;
    private int    barsSoFarToday = 0;
    private int    startBarIndex  = 0;
    private double todayVolume    = 0;

    // ── ATR state (timeframe-agnostic) ───────────────────────────────────────
    private double prevBarClose = Double.NaN;   // previous bar close for TR
    private int    atr14Count   = 0;            // Wilder ATR(14) bar counter
    private double atr14Sum     = 0;            // sum during first 14 bars
    private double atr14        = Double.NaN;   // current Wilder ATR(14)

    // ── VWAP history for lvwap (primitive ring buffer — no boxing, O(1) add) ──
    private static final int VWAP_BUF = 401;
    private final double[]   vwapRing = new double[VWAP_BUF];
    private int              vwapHead = 0;   // index of oldest element
    private int              vwapSize = 0;   // number of valid elements
    // Scratch buffer for linear-reg computation — avoids per-bar array allocation
    private final double[]   lrScratch = new double[VWAP_BUF];
    // avoidOpen flag set in process(), used by checkBarSignals() without snap
    private boolean processedAvoidOpen = false;

    // ── Hourly bar accumulator ────────────────────────────────────────────────
    private long    hourlyWinMs = -1;
    private double  hO, hH, hL, hC;
    private long    hVol;
    private int     hBarCount   = 0;      // 1-min bars in current hourly window
    private final Deque<OhlcCandle> hourlyBuf = new ArrayDeque<>();

    // Incremental hourly ATR (Wilder).
    // AFL (32-bit Windows app) uses x87 FPU in double-precision mode for intermediate calculations:
    // each Wilder step computes (prevATR * (N-1) + TR) / N in double, then stores as float32.
    // We replicate this: tr and prevHourlyCl are float32 (matching AFL's float32 OHLCV arrays),
    // but the Wilder accumulation and seed sum use double precision intermediates.
    private float  prevHourlyCl    = Float.NaN;    // previous hourly close for TR (float32 to match AFL)
    private int    hAtrCount       = 0;             // hourly bars seen for Wilder seed
    private double hAtrSeedSum     = 0;             // accumulator for first PERIODS TRs (double for precision)
    private float  hAtrVal         = Float.NaN;     // current Wilder ATR stored as float32 (matches AFL array)
    // Rolling buffer of last PERIODS ATR values → used for LR computation
    private final Deque<Float> hAtrBuf = new ArrayDeque<>();
    // Rolling buffer of last PERIODS LR values → used for PercentRank
    private final Deque<Float> hLrBuf  = new ArrayDeque<>();

    private double prevHourlyPRBATR    = Double.NaN;
    private double currentHourlyPRBATR = Double.NaN;
    // Debug: current hourly ATR and LR values (expanded to 1-min for logging)
    private float  currentHourlyATR   = Float.NaN;
    private float  currentHourlyLR    = Float.NaN;
    private int    hBarIdx            = 0;  // sequential hourly bar counter
    // AFL: state=-1 when PRBATR is null (insufficient history). Default to -1.
    // When currentHourlyPRBATR is NaN (first valid bar), Java mirrors AFL's null-comparison
    // behavior: NaN comparisons return false → hourlyState = -1.
    private int    hourlyState         = -1;
    private boolean prbatrValid        = false;

    // ── Tail-fire rewind state (for 15:29/15:30 day-end bars) ─────────────────
    // On days where the market closes at 15:29 or 15:30 (not 15:28), AFL's hourly
    // period [15:15-16:14] extends to include the late bar(s). Java fires the tail
    // optimistically at 15:28; if 15:29/15:30 arrives same day, we rewind the Wilder
    // step, update the last hourly bar to include the late bar, and re-fire.
    private int    tailFiredIstDay     = -1;
    private float  preTail_hAtrVal     = Float.NaN;
    private int    preTail_hAtrCount   = 0;
    private double preTail_hAtrSeedSum = 0;
    private float  preTail_prevHourlyCl = Float.NaN;
    private Float  preTail_hAtrBuf_droppedHead = null;
    private int    preTail_hLrBuf_size = 0;
    private Float  preTail_hLrBuf_droppedHead  = null;
    private float  preTail_currentHourlyATR   = Float.NaN;
    private float  preTail_currentHourlyLR    = Float.NaN;
    private double preTail_currentHourlyPRBATR = Double.NaN;
    private double preTail_prevHourlyPRBATR   = Double.NaN;
    private int    preTail_hourlyState = -1;
    private boolean preTail_prbatrValid = false;  // true after first valid PRBATR

    // ── 15-min bar accumulator ────────────────────────────────────────────────
    private long   f15WinMs = -1;
    private double f15O, f15H, f15L, f15C;
    private long   f15Vol;
    private final Deque<OhlcCandle> fifteenBuf = new ArrayDeque<>();

    // ── pctHour (from 15-min H4/L4) ──────────────────────────────────────────
    private double pctHour      = 0.0;
    private double frozenH4High = 4.0;
    private double frozenH4Low  = 4.0;

    // ── Cross-detection prev-bar values (1-min basis) ─────────────────────────
    private double prevUpper = Double.NaN;
    private double prevLower = Double.NaN;
    private double prevClose = Double.NaN;
    private double prevLow   = Double.NaN;

    // ── BarsSince counters (1-min basis, matching AFL) ────────────────────────
    private int barsSinceLowerTouch = 500_000;
    private int barsSinceUpperCross = 500_000;

    // AFL: iBuyPos = Flip(iBuy, iShort) is NULL until BOTH cross types have
    // occurred. Also, AFL's first day is null because bars_so_far_today needs
    // a prior-day reference. Java mirrors this with two guard flags:
    private boolean pastFirstDay        = false;  // true after first newDay seen
    private boolean crossLowerEverSeen  = false;  // true after first crossLower
    private boolean crossUpperEverSeen  = false;  // true after first crossUpper

    // ── Regime state ──────────────────────────────────────────────────────────
    private boolean iBuyPos   = false;
    private boolean iShortPos = true;
    // AFL: iBuy2 = Ref(iShortPos,-1) AND iBuyPos.  On the VERY FIRST flip from
    // null→bullish, AFL has Ref(null,-1)=null → iBuy2=null (no iBuy2High set).
    // Java guards this with a flag: flip detection is suppressed until iBuyPos
    // has been set at least once (i.e., the first initialization is skipped).
    private boolean iBuyPosInitialized = false;

    // ── Flip-bar detection ────────────────────────────────────────────────────
    private boolean iBuy2Pending   = false;
    private boolean iShort2Pending = false;

    // ── Breakout levels ───────────────────────────────────────────────────────
    // AFL: iBuy2High  = IIf(newday, Max(Open, ValueWhen(iBuy2, H)), ValueWhen(iBuy2, H))
    //      iShort2Low = IIf(newday, Min(Open, ValueWhen(iShort2, L)), ValueWhen(iShort2, L))
    // lastIBuy2BarH / lastIShort2BarL = AFL's ValueWhen(iBuy2, H) / ValueWhen(iShort2, L)
    // — updated only when iBuy2/iShort2 fires. iBuy2High is recomputed each bar.
    private double lastIBuy2BarH   = Double.NaN;
    private double lastIShort2BarL = Double.NaN;
    private double iBuy2High  = Double.NaN;
    private double iShort2Low = Double.NaN;

    // ── Position state ────────────────────────────────────────────────────────
    private boolean posLong  = false;
    private boolean posShort = false;
    private double  longEntryLevel  = Double.NaN;
    private double  shortEntryLevel = Double.NaN;

    // ── AFL ValueWhen stop references ─────────────────────────────────────────
    // AFL: BuyRef_forStop   = ValueWhen(Buy_raw,   iBuy2High)
    //      ShortRef_forStop = ValueWhen(Short_raw, iShort2Low)
    // Updated on every raw buy_s1 / short_s1 (not just ExRem-filtered entry).
    // AFL logs StopLong/StopShort as raw conditions (no position check).
    private double valueWhenBuyRaw   = Double.NaN;
    private double valueWhenShortRaw = Double.NaN;

    // ── ExRem state ───────────────────────────────────────────────────────────
    // Position-based ExRem (used for checkTick and position tracking)
    private boolean lastWasBuy   = false;
    private boolean lastWasShort = false;
    // AFL-exact ExRem: result=A&&can_fire; if(result) can_fire=false; if(B) can_fire=true
    // Buy_s3  = ExRem(buy_s1,  sell_s2)  → reset by sell_s2
    private boolean buyCanFire   = true;
    // Short_s3 = ExRem(short_s1, cover_s2) → reset by cover_s2
    private boolean shortCanFire = true;
    // Sell_s3  = ExRem(sell_s2,  buy_s3)  → reset by buy_s3
    private boolean sellCanFire  = true;
    // Cover_s3 = ExRem(cover_s2, short_s3) → reset by short_s3
    private boolean coverCanFire = true;
    // Second pass ExRem for _final signals and position tracking (AFL lines 149-152)
    private boolean buyFinalCanFire   = true;
    private boolean sellFinalCanFire  = true;
    private boolean shortFinalCanFire = true;
    private boolean coverFinalCanFire = true;

    // ── Snapshot of current-bar process() output ──────────────────────────────
    private ProcessSnapshot snap;

    // ═══════════════════════════════════════════════════════════════════════════
    // Public API
    // ═══════════════════════════════════════════════════════════════════════════

    public synchronized void reset() {
        barIndex = 0;
        vwapSumPV = 0; vwapSumV = 0; prevIstDay = -1; currentMonth = null;
        prevDayVwap = 0; barsSoFarToday = 0; startBarIndex = 0; todayVolume = 0;
        prevBarClose = Double.NaN; atr14Count = 0; atr14Sum = 0; atr14 = Double.NaN;
        vwapHead = 0; vwapSize = 0;
        processedAvoidOpen = false;
        hourlyWinMs = -1; hO = hH = hL = hC = 0; hVol = 0; hBarCount = 0;
        hourlyBuf.clear();
        prevHourlyCl = Float.NaN; hAtrCount = 0; hAtrSeedSum = 0; hAtrVal = Float.NaN;
        hAtrBuf.clear(); hLrBuf.clear();
        prevHourlyPRBATR = Double.NaN; currentHourlyPRBATR = Double.NaN; hourlyState = -1; prbatrValid = false;
        f15WinMs = -1; f15O = f15H = f15L = f15C = 0; f15Vol = 0;
        fifteenBuf.clear();
        pctHour = 0.0; frozenH4High = 4.0; frozenH4Low = 4.0;
        prevUpper = Double.NaN; prevLower = Double.NaN;
        prevClose = Double.NaN; prevLow   = Double.NaN;
        barsSinceLowerTouch = 500_000; barsSinceUpperCross = 500_000;
        pastFirstDay = false; crossLowerEverSeen = false; crossUpperEverSeen = false;
        iBuyPos = false; iShortPos = true; iBuyPosInitialized = false;
        iBuy2Pending = false; iShort2Pending = false;
        lastIBuy2BarH = Double.NaN; lastIShort2BarL = Double.NaN;
        iBuy2High = Double.NaN; iShort2Low = Double.NaN;
        posLong = false; posShort = false;
        longEntryLevel = Double.NaN; shortEntryLevel = Double.NaN;
        lastWasBuy = false; lastWasShort = false;
        buyCanFire = true; shortCanFire = true; sellCanFire = true; coverCanFire = true;
        buyFinalCanFire = true; sellFinalCanFire = true; shortFinalCanFire = true; coverFinalCanFire = true;
        valueWhenBuyRaw = Double.NaN; valueWhenShortRaw = Double.NaN;
        snap = null;
    }

    /**
     * Selective reset after warmup: clears only 1-min intraday state (ATR14,
     * VWAP, prevBarClose) so the date-gap between warmup end and replay start
     * doesn't spike ATR14 or corrupt VWAP.
     *
     * Hourly regime state (hourlyBuf, PRBATR, istate) is PRESERVED — AFL has no
     * Dec 2023 data so its Jan 1 2024 state comes directly from Nov 30 2023.
     * Java's DB also ends Nov 30 2023, so after full warmup both carry identical
     * Nov 30 state into Jan 1.
     *
     * Position state (posLong, posShort, iBuyPos, iBuy2High, iShort2Low) is also
     * preserved — it too reflects Nov 30 2023, matching AFL exactly.
     */
    public synchronized void resetIntraDayState() {
        // Clear 1-min intraday state only
        prevBarClose  = Double.NaN;
        atr14Count    = 0; atr14Sum = 0; atr14 = Double.NaN;
        vwapSumPV     = 0; vwapSumV = 0;
        vwapHead = 0; vwapSize = 0;
        prevIstDay    = -1; currentMonth = null;
        barsSoFarToday = 0; startBarIndex = 0; todayVolume = 0; prevDayVwap = 0;
        processedAvoidOpen = false;
        f15WinMs = -1; f15O = f15H = f15L = f15C = 0; f15Vol = 0;
        prevUpper = Double.NaN; prevLower = Double.NaN;
        prevClose = Double.NaN; prevLow   = Double.NaN;
        barIndex = 0;
        snap = null;
        // Kept: hourlyBuf, hourlyWinMs, hO/hH/hL/hC/hVol, hBarCount,
        //       hourlyState, prbatrValid,
        //       currentHourlyPRBATR, prevHourlyPRBATR,
        //       iBuyPos, iShortPos, iBuy2High, iShort2Low,
        //       barsSinceLowerTouch, barsSinceUpperCross,
        //       posLong, posShort, longEntryLevel, shortEntryLevel,
        //       lastWasBuy, lastWasShort, lastWasSell, lastWasCover, iBuy2Pending, iShort2Pending,
        //       pctHour, frozenH4High, frozenH4Low, fifteenBuf
    }

    public synchronized double getAtr14()             { return atr14;             }
    public synchronized double getIBuy2High()         { return iBuy2High;         }
    public synchronized double getIShort2Low()        { return iShort2Low;        }
    /** Stop reference for long exits: ValueWhen(Buy_raw, iBuy2High). */
    public synchronized double getValueWhenBuyRaw()   { return valueWhenBuyRaw;   }
    /** Stop reference for short exits: ValueWhen(Short_raw, iShort2Low). */
    public synchronized double getValueWhenShortRaw() { return valueWhenShortRaw; }

    public void warmUp(List<OhlcCandle> bars) {
        log.info("SwingSignalEngine: warming up on {} bars…", bars.size());
        for (OhlcCandle bar : bars) process(bar);
        log.info("Warm-up done. iBuyPos={} posLong={} posShort={}", iBuyPos, posLong, posShort);
    }

    public static List<SwingBarResult> computeBatch(List<OhlcCandle> bars) {
        SwingSignalEngine engine = new SwingSignalEngine();
        List<SwingBarResult> results = new ArrayList<>(bars.size());
        for (OhlcCandle bar : bars) {
            SwingBarResult ind = engine.process(bar);
            List<SignalType> signals = engine.checkBarSignals(bar);
            results.add(new SwingBarResult(
                    ind.vwap(), ind.lvwap(), ind.upper(), ind.lower(),
                    ind.iBuyPos(), signals, Double.NaN));
        }
        return results;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Phase 1: Indicator update (per 1-min bar)
    // ═══════════════════════════════════════════════════════════════════════════

    public synchronized SwingBarResult process(OhlcCandle bar) {

        // ── Fast epoch-based time fields (no ZonedDateTime needed for hot path) ─
        long epochMs  = bar.windowStart().toEpochMilli();
        long istMs    = epochMs + IST_OFFSET_MS;
        int  minIST   = (int)((istMs % 86_400_000L) / 60_000L);
        int  istDay   = (int)(istMs / 86_400_000L);

        // ── New day ───────────────────────────────────────────────────────────
        boolean newDay = istDay != prevIstDay;

        if (newDay) {
            // AFL: on the first day VWAP is null → prevDayVwap (=yvwap) stays 0.
            // Only carry over vwap to yvwap when transitioning from day 2+.
            if (vwapSumV > 0 && pastFirstDay) prevDayVwap = vwapSumPV / vwapSumV;
            vwapSumPV      = 0;
            vwapSumV       = 0;
            barsSoFarToday = 0;
            todayVolume    = 0;
            // AFL's first day is all-null (bars_so_far_today needs a prior-day ref).
            // pastFirstDay becomes true only on the SECOND day onward — check BEFORE
            // updating prevIstDay so that on the very first bar (prevIstDay==-1 →
            // first day start) pastFirstDay stays false.
            if (prevIstDay >= 0) pastFirstDay = true;
            prevIstDay = istDay;
            // AFL: iBuy2High  = IIf(newday, Max(Open, ValueWhen(iBuy2, H)),  ValueWhen(iBuy2, H))
            //      iShort2Low = IIf(newday, Min(Open, ValueWhen(iShort2, L)), ValueWhen(iShort2, L))
            // On newday bars use max/min with open; will be recomputed below after this block.
        }

        // AFL: StartBar = ValueWhen(TimeNum() == 091500, BarIndex()) — only updates at 09:15
        if (minIST == 555) {  // 9:15 AM = 555 minutes from midnight IST
            startBarIndex = barIndex;
        }

        // Recompute iBuy2High / iShort2Low every bar from their ValueWhen bases.
        // AFL evaluates the IIf formula on every bar, so non-newday bars always show
        // ValueWhen(iBuy2, H) (not the inflated newday value from prior bar).
        if (!Double.isNaN(lastIBuy2BarH)) {
            // AFL: IIf(newday, Max(Open, ValueWhen(iBuy2,H)), ValueWhen(iBuy2,H)) — all float32
            iBuy2High  = newDay ? (float) Math.max((float) bar.open(), (float) lastIBuy2BarH) : lastIBuy2BarH;
        }
        if (!Double.isNaN(lastIShort2BarL)) {
            iShort2Low = newDay ? (float) Math.min((float) bar.open(), (float) lastIShort2BarL) : lastIShort2BarL;
        }
        barsSoFarToday++;
        todayVolume += bar.volume();

        // ── VWAP ─────────────────────────────────────────────────────────────
        double average = (bar.high() + bar.low() + bar.close()) / 3.0;
        vwapSumPV += average * bar.volume();
        vwapSumV  += bar.volume();
        // AFL: VWAP = Sum(avg*V) / TodayVolume; TodayVolume = max(1, sumV) sentinel
        double todayVol = todayVolume <= 0 ? 1 : todayVolume;
        double vwap = vwapSumV > 0 ? vwapSumPV / vwapSumV : 0;

        // ── True Range (atrIntraday = ATR(1), timeframe of incoming bars) ────
        double tr1m = Double.isNaN(prevBarClose)
                ? (bar.high() - bar.low())
                : Math.max(bar.high() - bar.low(),
                    Math.max(Math.abs(bar.high() - prevBarClose),
                             Math.abs(bar.low()  - prevBarClose)));

        // ── Wilder ATR(14) on incoming bar timeframe ───────────────────────
        atr14Count++;
        if (atr14Count <= 14) {
            atr14Sum += tr1m;
            if (atr14Count == 14) atr14 = atr14Sum / 14.0;
        } else {
            atr14 = (atr14 * 13.0 + tr1m) / 14.0;
        }

        // ── Hourly accumulation (for istate/PRBATR) ───────────────────────────
        // AFL uses wall-clock hourly periods: [09:15-10:14], [10:15-11:14], ...,
        // [14:15-15:14], then a tail [15:15-15:28] at the last bar.
        // Java replicates this with three triggers:
        //   1. isHourlyBoundary (:14 bars): normal end-of-window fire, bar included.
        //   2. isLastBarOfDay (15:28): immediate tail fire, bar included.
        //   3. skippedBoundary: when a circuit-breaker gap causes the :14 bar to be
        //      missing, the accumulated window fires WITHOUT the current bar when it
        //      arrives in the next hourly period.
        //   4. newHourlyDay (backup): fires any residual tail from 15:29/15:30 days.
        // epochMs, istMs, minIST already computed at top of process()
        boolean isHourlyBoundary = (minIST % 60) == 14;
        boolean isLastBarOfDay   = (minIST == 928);   // 15:28 IST — most common day end
        boolean newHourlyDay = hourlyWinMs >= 0
                && (istMs / 86_400_000L) != ((hourlyWinMs + IST_OFFSET_MS) / 86_400_000L);

        // Hourly period index (0=[09:15-10:14], 1=[10:15-11:14], ...) based on wall clock.
        // Periods start at 09:15 (minIST=555) and are 60 minutes wide.
        int currentPeriod = minIST >= 555 ? (minIST - 555) / 60 : -1;
        int windowPeriod  = -2;
        if (hourlyWinMs >= 0) {
            int winMin   = (int) (((hourlyWinMs + IST_OFFSET_MS) % 86_400_000L) / 60_000L);
            windowPeriod = winMin >= 555 ? (winMin - 555) / 60 : -1;
        }
        // Fire accumulated window early if bar jumped to a later hourly period (circuit breaker gap)
        boolean skippedBoundary = hourlyWinMs >= 0 && !newHourlyDay
                && currentPeriod > windowPeriod;

        // Step 1: fire any residual tail from a 15:29/15:30 day ending (backup path)
        if (newHourlyDay && hBarCount > 0) {
            OhlcCandle tailBar = new OhlcCandle(bar.symbol(),
                    Instant.ofEpochMilli(hourlyWinMs),
                    Instant.ofEpochMilli(hourlyWinMs + 3_600_000L),
                    hO, hH, hL, hC, hVol, 0, hBarCount);
            hourlyBuf.addLast(tailBar);
            if (hourlyBuf.size() > HOURLY_BUF) hourlyBuf.pollFirst();
            recomputeHourlyState();
            hourlyWinMs = -1;
            hBarCount = 0;
        }

        // Step 2: fire accumulated window when circuit-breaker gap crossed a :14 boundary.
        // The current bar is NOT included — it belongs to the next period.
        if (skippedBoundary && hBarCount > 0) {
            OhlcCandle gapped = new OhlcCandle(bar.symbol(),
                    Instant.ofEpochMilli(hourlyWinMs),
                    Instant.ofEpochMilli(hourlyWinMs + 3_600_000L),
                    hO, hH, hL, hC, hVol, 0, hBarCount);
            hourlyBuf.addLast(gapped);
            if (hourlyBuf.size() > HOURLY_BUF) hourlyBuf.pollFirst();
            recomputeHourlyState();
            hourlyWinMs = -1;
            hBarCount = 0;
        }

        // Step 3: process today's bar
        boolean isLate1528 = (minIST == 929 || minIST == 930)
                && tailFiredIstDay == istDay
                && !hourlyBuf.isEmpty();
        if (isLate1528) {
            // Late day-end bar: market closed at 15:29 or 15:30 instead of 15:28.
            // Rewind the 15:28 tail fire, merge this bar into the last hourly bar,
            // and re-fire. AFL's period [15:15-16:14] includes all bars up to market close.
            rewindTailFire();
            OhlcCandle last = hourlyBuf.peekLast();
            hourlyBuf.pollLast();
            double newH = Math.max(last.high(), bar.high());
            double newL = Math.min(last.low(),  bar.low());
            double newC = bar.close();
            long   newVol = last.volume() + bar.volume();
            OhlcCandle extended = new OhlcCandle(last.symbol(),
                    last.windowStart(), last.windowEnd(),
                    last.open(), newH, newL, newC, newVol,
                    0, last.timeframeMinutes() + 1);
            fireTailWithSave(extended);
        } else if (isLastBarOfDay && hourlyWinMs >= 0) {
            // Fire the [15:15-15:28] tail optimistically — AFL's typical last bar of day.
            // If 15:29/15:30 follows (late close), we rewind and re-fire above.
            hH = Math.max(hH, bar.high()); hL = Math.min(hL, bar.low());
            hC = bar.close(); hVol += bar.volume(); hBarCount++;
            OhlcCandle tailBar = new OhlcCandle(bar.symbol(),
                    Instant.ofEpochMilli(hourlyWinMs),
                    Instant.ofEpochMilli(hourlyWinMs + 3_600_000L),
                    hO, hH, hL, hC, hVol, 0, hBarCount);
            fireTailWithSave(tailBar);
            tailFiredIstDay = istDay;
            hourlyWinMs = -1;
            hBarCount = 0;
        } else if (isHourlyBoundary && hourlyWinMs >= 0) {
            // :14 bar is the LAST bar of the completed window — include it and fire
            hH = Math.max(hH, bar.high()); hL = Math.min(hL, bar.low());
            hC = bar.close(); hVol += bar.volume(); hBarCount++;
            OhlcCandle completed = new OhlcCandle(bar.symbol(),
                    Instant.ofEpochMilli(hourlyWinMs),
                    Instant.ofEpochMilli(hourlyWinMs + 3_600_000L),
                    hO, hH, hL, hC, hVol, 0, hBarCount);
            hourlyBuf.addLast(completed);
            if (hourlyBuf.size() > HOURLY_BUF) hourlyBuf.pollFirst();
            recomputeHourlyState();
            hourlyWinMs = -1;
            hBarCount = 0;
        } else if (hourlyWinMs < 0) {
            // Start new window (first bar of day, or first bar after any fire)
            hourlyWinMs = epochMs;
            hO = bar.open(); hH = bar.high(); hL = bar.low(); hC = bar.close(); hVol = bar.volume();
            hBarCount = 1;
        } else {
            hH = Math.max(hH, bar.high()); hL = Math.min(hL, bar.low());
            hC = bar.close(); hVol += bar.volume(); hBarCount++;
        }

        // ── 15-min accumulation (for pctHour / _h4_exp) ───────────────────────
        long f15WinStart = (epochMs / 900_000L) * 900_000L;

        if (f15WinMs < 0) {
            f15WinMs = f15WinStart;
            f15O = bar.open(); f15H = bar.high(); f15L = bar.low(); f15C = bar.close(); f15Vol = bar.volume();
        } else if (f15WinStart != f15WinMs) {
            OhlcCandle c15 = new OhlcCandle(bar.symbol(),
                    Instant.ofEpochMilli(f15WinMs),
                    Instant.ofEpochMilli(f15WinMs + 900_000L),
                    f15O, f15H, f15L, f15C, f15Vol, 0, 15);
            on15mClose(c15);
            f15WinMs = f15WinStart;
            f15O = bar.open(); f15H = bar.high(); f15L = bar.low(); f15C = bar.close(); f15Vol = bar.volume();
        } else {
            f15H = Math.max(f15H, bar.high()); f15L = Math.min(f15L, bar.low());
            f15C = bar.close(); f15Vol += bar.volume();
        }

        // ── VWAP history (for lvwap = LinearReg(VWAP, len)) ──────────────────
        // AFL's first day has null VWAP, but AFL's internal arrays store null as 0.
        // LinearReg therefore sees 375 zeros from day 1, giving blended LR values
        // on day 2 early bars (e.g., lvwap≈4056 with 19 zeros + 1 real Jan-2 bar).
        // Java mirrors this by adding 0.0 (not the real VWAP) on day 1.
        double vwapToAdd = pastFirstDay ? vwap : 0.0;
        if (vwapSize < VWAP_BUF) {
            vwapRing[(vwapHead + vwapSize) % VWAP_BUF] = vwapToAdd;
            vwapSize++;
        } else {
            vwapRing[vwapHead] = vwapToAdd;   // overwrite oldest
            vwapHead = (vwapHead + 1) % VWAP_BUF;
        }

        // ── lvwap: LinearReg of VWAP over len bars (timeframe-agnostic) ──────
        int len = computeLen();
        double lvwap = computeLvwap(len);

        // ── upper / lower per 1-min bar ───────────────────────────────────────
        double upper, lower;
        if (pctHour <= VOL_T1)       { upper = lvwap + tr1m + UA; lower = lvwap - tr1m - LA; }
        else if (pctHour < VOL_T2)   { upper = lvwap + tr1m + UB; lower = lvwap - tr1m - LB; }
        else if (pctHour < VOL_T3)   { upper = lvwap + tr1m + UC; lower = lvwap - tr1m - LC; }
        else                          { upper = lvwap + tr1m + UD; lower = lvwap - tr1m - LD; }

        // ── Cross detection: AFL Cross(lower, Low) and Cross(C, upper) on 1-min
        // AFL's first day is all-null (bars_so_far_today needs a prior-day ref),
        // so no crosses can be detected on day 1. Guard with pastFirstDay.
        // AFL: iBuy = BarsSince(crossLower) > BarsSince(crossUpper) — null until
        // BOTH have occurred. Guard iBuyPos update with crossLower/UpperEverSeen.
        boolean crossLower = false, crossUpper = false;
        if (pastFirstDay) {
            // Cross(lower, Low) = lower crosses above Low = Low broke below lower band
            crossLower = !Double.isNaN(prevLower) && !Double.isNaN(prevLow)
                    && lower > bar.low() && prevLower <= prevLow;
            // Cross(C, upper) = close crosses above upper band
            crossUpper = !Double.isNaN(prevClose) && !Double.isNaN(prevUpper)
                    && bar.close() > upper && prevClose <= prevUpper;
        }

        barsSinceLowerTouch++;
        barsSinceUpperCross++;
        if (crossLower) { barsSinceLowerTouch = 0; crossLowerEverSeen = true; }
        if (crossUpper) { barsSinceUpperCross = 0; crossUpperEverSeen = true; }

        // ── iBuyPos update per 1-min bar ──────────────────────────────────────
        // AFL: iBuyPos = Flip(iBuy, iShort) — null until BOTH types have fired.
        if (crossLowerEverSeen && crossUpperEverSeen) {
            boolean iBuy = barsSinceLowerTouch > barsSinceUpperCross;
            boolean prevIBuyPos = this.iBuyPos;
            this.iBuyPos   = iBuy;
            this.iShortPos = !iBuy;

            // AFL: iBuy2 = Ref(iShortPos,-1) AND iBuyPos.
            // On the very first initialization (iBuyPosInitialized=false), AFL has
            // Ref(null,-1) = null → iBuy2=null → no iBuy2High set. Suppress here.
            if (iBuyPosInitialized) {
                boolean justFlippedBullish = !prevIBuyPos && this.iBuyPos;
                boolean justFlippedBearish =  prevIBuyPos && !this.iBuyPos;
                if (justFlippedBullish) {
                    lastIBuy2BarH = bar.high();
                    iBuy2High     = newDay ? (float) Math.max((float) bar.open(), (float) bar.high()) : bar.high();
                    iBuy2Pending  = true;
                }
                if (justFlippedBearish) {
                    lastIShort2BarL = bar.low();
                    iShort2Low      = newDay ? (float) Math.min((float) bar.open(), (float) bar.low()) : bar.low();
                    iShort2Pending  = true;
                }
            }
            iBuyPosInitialized = true;
        }

        prevUpper = upper;
        prevLower = lower;
        prevClose = bar.close();
        prevLow   = bar.low();
        prevBarClose = bar.close();

        // ── avoidOpen: set for checkBarSignals() without building full snapshot ─
        processedAvoidOpen = (minIST < 570);  // before 9:30 AM IST

        // ── Snapshot all Phase-1 state for buildLogEntry() — only when logging ─
        if (logConsumer != null) {
            ZonedDateTime barTime = bar.windowStart().atZone(IST);
            String barMonth = barTime.getYear() + "-" + barTime.getMonthValue();
            boolean newMonth = !barMonth.equals(currentMonth);
            if (newMonth) currentMonth = barMonth;
            int hh = barTime.getHour(), mm = barTime.getMinute(), ss = barTime.getSecond();
            int tn = hh * 10_000 + mm * 100 + ss;
            int dn = barTime.getYear() * 10_000
                   + barTime.getMonthValue() * 100
                   + barTime.getDayOfMonth();
            String dt = String.format("%04d/%02d/%02d %02d:%02d:%02d",
                    barTime.getYear(), barTime.getMonthValue(), barTime.getDayOfMonth(),
                    hh, mm, ss);
            snap = new ProcessSnapshot(
                    barIndex, dt, dn, tn,
                    bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(),
                    barsSoFarToday, startBarIndex,
                    pastFirstDay ? todayVol : 1.0,
                    average,
                    pastFirstDay ? vwap : 0.0,
                    newDay ? 1 : 0, prevDayVwap, newMonth ? 1 : 0,
                    hourlyState, currentHourlyPRBATR,
                    len,
                    lvwap,
                    tr1m,
                    Double.isNaN(atr14) ? 0.0 : atr14,
                    frozenH4High,
                    frozenH4Low,
                    pctHour,
                    upper,
                    lower,
                    iBuyPos, iShortPos,
                    iBuy2Pending ? 1 : 0,
                    iShort2Pending ? 1 : 0,
                    iBuy2High, iShort2Low,
                    tn < 93_000 ? 1 : 0,
                    posLong, posShort,
                    longEntryLevel, shortEntryLevel,
                    lastWasBuy, lastWasShort
            );
        } else {
            snap = null;
        }

        // Clear one-bar flip flags after capturing them in the snapshot
        iBuy2Pending   = false;
        iShort2Pending = false;

        barIndex++;

        return new SwingBarResult(
                vwap, lvwap, upper, lower, iBuyPos, List.of(), Double.NaN);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Phase 2: Signal checking
    // ═══════════════════════════════════════════════════════════════════════════

    public synchronized List<SignalType> checkBarSignals(OhlcCandle bar) {
        boolean avoidOpen = processedAvoidOpen;

        // ── Raw signals (Stage 1) ─────────────────────────────────────────────
        // AFL compares float32 H/L to float32 iBuy2High/iShort2Low — cast both sides to match
        boolean buy_s1   = !avoidOpen && iBuyPos  && !Double.isNaN(iBuy2High)  && (float) bar.high() > (float) iBuy2High;
        boolean short_s1 = !avoidOpen && iShortPos && !Double.isNaN(iShort2Low) && (float) bar.low()  < (float) iShort2Low;

        // ── AFL ValueWhen: track reference at every raw signal ────────────────
        // AFL: BuyRef_forStop = ValueWhen(Buy_raw, iBuy2High) — updates on ANY buy_s1
        if (buy_s1)   valueWhenBuyRaw   = iBuy2High;
        if (short_s1) valueWhenShortRaw = iShort2Low;

        double buyRef   = Double.isNaN(valueWhenBuyRaw)   ? 0 : valueWhenBuyRaw;
        double shortRef = Double.isNaN(valueWhenShortRaw) ? 0 : valueWhenShortRaw;

        // ── Stop checks (AFL: raw conditions, no position gate) ───────────────
        // AFL logs StopLong/StopShort as raw formulas regardless of open position.
        boolean stopLongRaw  = !Double.isNaN(valueWhenBuyRaw)   && !Double.isNaN(atr14)
                && bar.low()  <= valueWhenBuyRaw   - atr14 * SL_ATR;
        boolean stopShortRaw = !Double.isNaN(valueWhenShortRaw) && !Double.isNaN(atr14)
                && bar.high() >= valueWhenShortRaw + atr14 * SL_ATR;

        // Gated versions used for actual trading exits
        boolean stopLong  = posLong  && stopLongRaw;
        boolean stopShort = posShort && stopShortRaw;

        // ── Stage 2 ───────────────────────────────────────────────────────────
        boolean sell_s2  = short_s1 || stopLongRaw;
        boolean cover_s2 = buy_s1   || stopShortRaw;

        // ── Stage 3: AFL ExRem (exact algorithm) ─────────────────────────────
        // AFL lines 137-142:  result=A&&can_fire; if(result) can_fire=false; if(B) can_fire=true
        // B fires AFTER A check → same-bar {A&&can_fire=true, B}: A fires, B resets for NEXT bar
        // same-bar {A&&can_fire=false, B}: A blocked, B resets → A can fire next bar

        // Buy_s3 = ExRem(buy_s1, sell_s2)
        boolean buy_s3 = buy_s1 && buyCanFire;
        if (buy_s3)  buyCanFire = false;
        if (sell_s2) buyCanFire = true;

        // Short_s3 = ExRem(short_s1, cover_s2)
        boolean short_s3 = short_s1 && shortCanFire;
        if (short_s3) shortCanFire = false;
        if (cover_s2) shortCanFire = true;

        // Sell_s3 = ExRem(sell_s2, buy_s3)
        boolean sell_s3 = sell_s2 && sellCanFire;
        if (sell_s3) sellCanFire = false;
        if (buy_s3)  sellCanFire = true;

        // Cover_s3 = ExRem(cover_s2, short_s3)
        boolean cover_s3 = cover_s2 && coverCanFire;
        if (cover_s3) coverCanFire = false;
        if (short_s3) coverCanFire = true;

        // ── Stage 4: second ExRem pass → _final (AFL lines 149-152) ──────────
        // AFL: Buy_final = ExRem(Buy_s3, Sell_s3); PosLong = Flip(Buy_final, Sell_final)
        boolean buy_final = buy_s3 && buyFinalCanFire;
        if (buy_final) buyFinalCanFire = false;
        if (sell_s3)   buyFinalCanFire = true;

        boolean sell_final = sell_s3 && sellFinalCanFire;
        if (sell_final) sellFinalCanFire = false;
        if (buy_final)  sellFinalCanFire = true;

        boolean short_final = short_s3 && shortFinalCanFire;
        if (short_final) shortFinalCanFire = false;
        if (cover_s3)    shortFinalCanFire = true;

        boolean cover_final = cover_s3 && coverFinalCanFire;
        if (cover_final) coverFinalCanFire = false;
        if (short_final) coverFinalCanFire = true;

        // ── Final signals (position tracking uses _final, matching AFL Flip) ─
        boolean prevPosLong  = posLong;
        boolean prevPosShort = posShort;

        List<SignalType> signals = null;  // lazy — most bars have no signals

        if (posShort && buy_final) {
            signals = new ArrayList<>(4);
            signals.add(SignalType.SHORT_EXIT);
            signals.add(SignalType.LONG_ENTRY);
            posShort = false; posLong = true;
            lastWasShort = false; lastWasBuy = true;
            longEntryLevel = iBuy2High;
        } else if (posLong && short_final) {
            signals = new ArrayList<>(4);
            signals.add(SignalType.LONG_EXIT);
            signals.add(SignalType.SHORT_ENTRY);
            posLong = false; posShort = true;
            lastWasBuy = false; lastWasShort = true;
            shortEntryLevel = iShort2Low;
        } else {
            if (stopLong) {
                if (signals == null) signals = new ArrayList<>(2);
                signals.add(SignalType.LONG_EXIT);
                posLong = false; lastWasBuy = false;
            }
            if (stopShort) {
                if (signals == null) signals = new ArrayList<>(2);
                signals.add(SignalType.SHORT_EXIT);
                posShort = false; lastWasShort = false;
            }
            if (buy_final && !posLong) {
                if (signals == null) signals = new ArrayList<>(2);
                signals.add(SignalType.LONG_ENTRY);
                posLong = true; lastWasBuy = true;
                longEntryLevel = iBuy2High;
            }
            if (short_final && !posShort) {
                if (signals == null) signals = new ArrayList<>(2);
                signals.add(SignalType.SHORT_ENTRY);
                posShort = true; lastWasShort = true;
                shortEntryLevel = iShort2Low;
            }
        }

        boolean flipShortToLong = prevPosShort && buy_final;
        boolean flipLongToShort = prevPosLong  && short_final;

        // ── Emit log entry ────────────────────────────────────────────────────
        if (logConsumer != null && snap != null) {
            double h4   = snap.frozenH4High;
            double l4   = snap.frozenH4Low;
            double diff = Double.isNaN(h4) || Double.isNaN(l4) ? 0 : h4 - l4;
            double mid  = Double.isNaN(h4) || Double.isNaN(l4) ? 1 : (h4 + l4) / 2.0;
            double pct  = snap.pctHour;

            double buyPrice   = Double.isNaN(longEntryLevel)  ? 0 : longEntryLevel;
            double shortPrice = Double.isNaN(shortEntryLevel) ? 0 : shortEntryLevel;

            logConsumer.accept(new SwingBarLogEntry(
                snap.bar, snap.datetime, snap.date, snap.timenum,
                snap.open, snap.high, snap.low, snap.close, snap.volume,
                snap.barsSoFarToday, snap.startBarIndex, snap.todayVolume,
                snap.average, snap.vwap, snap.newday, snap.yvwap, snap.newmonth,
                snap.istate, snap.iPRBATR,
                Float.isNaN(currentHourlyATR) ? 0.0 : currentHourlyATR,
                Float.isNaN(currentHourlyLR)  ? 0.0 : currentHourlyLR,
                snap.len, snap.lvwap,
                snap.atrIntraday, snap.ATR14,
                snap.frozenH4High, snap.frozenH4Low,
                snap.frozenH4High, snap.frozenH4Low,  // h_hour = _h4_exp, l_hour = _l4_exp
                diff, mid, pct,
                pct <= VOL_T3 ? 1 : 0,
                Double.isNaN(snap.upper) ? 0 : snap.upper,
                Double.isNaN(snap.lower) ? 0 : snap.lower,
                snap.iBuyPos ? 1 : 0, snap.iBuyPos ? 0 : 1,
                snap.iBuyPos ? 1 : 0, snap.iBuyPos ? 0 : 1,
                snap.iBuy2, snap.iShort2,
                Double.isNaN(snap.iBuy2High)  ? 0 : snap.iBuy2High,
                Double.isNaN(snap.iShort2Low) ? 0 : snap.iShort2Low,
                snap.avoidOpen,
                buy_s1 ? 1 : 0, short_s1 ? 1 : 0, short_s1 ? 1 : 0, buy_s1 ? 1 : 0,
                stopLongRaw ? 1 : 0, stopShortRaw ? 1 : 0, buyRef, shortRef,
                sell_s2 ? 1 : 0, cover_s2 ? 1 : 0,
                buy_s3 ? 1 : 0, sell_s3 ? 1 : 0, short_s3 ? 1 : 0, cover_s3 ? 1 : 0,
                buyPrice, shortPrice, shortPrice, buyPrice,
                buy_final ? 1 : 0, sell_final ? 1 : 0, short_final ? 1 : 0, cover_final ? 1 : 0,
                posLong ? 1 : 0, posShort ? 1 : 0,
                flipShortToLong ? 1 : 0, flipLongToShort ? 1 : 0
            ));
        }

        if (signals != null && snap != null)
            log.info("[bar {}] signals={} posL={} posS={}", snap.bar, signals, posLong, posShort);

        return signals != null ? signals : List.of();
    }

    /** Called for live tick checking (not logged). */
    public synchronized List<SignalType> checkTick(double price, Instant tickTime) {
        ZonedDateTime t = tickTime.atZone(IST);
        int timeNum = t.getHour() * 10_000 + t.getMinute() * 100;
        boolean avoidOpen = timeNum < 93_000;

        List<SignalType> signals = new ArrayList<>();

        if (posLong && !Double.isNaN(longEntryLevel) && !Double.isNaN(atr14)
                && price < longEntryLevel - atr14 * SL_ATR) {
            signals.add(SignalType.LONG_EXIT);
            posLong = false; lastWasBuy = false;
        }
        if (posShort && !Double.isNaN(shortEntryLevel) && !Double.isNaN(atr14)
                && price > shortEntryLevel + atr14 * SL_ATR) {
            signals.add(SignalType.SHORT_EXIT);
            posShort = false; lastWasShort = false;
        }
        if (!avoidOpen) {
            if (iBuyPos && !lastWasBuy && !Double.isNaN(iBuy2High) && price > iBuy2High) {
                if (posShort) { signals.add(SignalType.SHORT_EXIT); posShort = false; lastWasShort = false; }
                signals.add(SignalType.LONG_ENTRY);
                posLong = true; lastWasBuy = true; longEntryLevel = iBuy2High;
            }
            if (iShortPos && !lastWasShort && !Double.isNaN(iShort2Low) && price < iShort2Low) {
                if (posLong) { signals.add(SignalType.LONG_EXIT); posLong = false; lastWasBuy = false; }
                signals.add(SignalType.SHORT_ENTRY);
                posShort = true; lastWasShort = true; shortEntryLevel = iShort2Low;
            }
        }
        return signals;
    }

    // ── Log consumer ─────────────────────────────────────────────────────────
    private volatile java.util.function.Consumer<SwingBarLogEntry> logConsumer;
    public void setLogConsumer(java.util.function.Consumer<SwingBarLogEntry> c) { this.logConsumer = c; }

    // ═══════════════════════════════════════════════════════════════════════════
    // Internal helpers
    // ═══════════════════════════════════════════════════════════════════════════

    /** Called when a 15-min bar completes. Updates pctHour / frozenH4 only. */
    private void on15mClose(OhlcCandle c15) {
        fifteenBuf.addLast(c15);
        if (fifteenBuf.size() > 50) fifteenBuf.pollFirst();
        recomputePctHour();
    }

    private void recomputePctHour() {
        // AFL log was generated with h_hour = l_hour = 4 (period constant, not actual price)
        // diff=0, pctHour=0 → always tier 1 (upper+5, lower-20)
        frozenH4High = 4.0;
        frozenH4Low  = 4.0;
        pctHour      = 0.0;
    }

    /**
     * Fires the given hourly bar through {@link #recomputeHourlyState()} AFTER
     * snapshotting all Wilder/LR/PRBATR state so that a subsequent late-close
     * bar (15:29 or 15:30) can rewind this step and re-fire with the bar merged
     * into the hourly window. Only used for the day-end tail fire.
     */
    private void fireTailWithSave(OhlcCandle tailBar) {
        preTail_hAtrVal           = hAtrVal;
        preTail_hAtrCount         = hAtrCount;
        preTail_hAtrSeedSum       = hAtrSeedSum;
        preTail_prevHourlyCl      = prevHourlyCl;
        preTail_hAtrBuf_droppedHead = (hAtrBuf.size() == PERIODS) ? hAtrBuf.peekFirst() : null;
        preTail_hLrBuf_size       = hLrBuf.size();
        preTail_hLrBuf_droppedHead = (hLrBuf.size() == PERIODS + 1) ? hLrBuf.peekFirst() : null;
        preTail_currentHourlyATR  = currentHourlyATR;
        preTail_currentHourlyLR   = currentHourlyLR;
        preTail_currentHourlyPRBATR = currentHourlyPRBATR;
        preTail_prevHourlyPRBATR  = prevHourlyPRBATR;
        preTail_hourlyState       = hourlyState;
        preTail_prbatrValid       = prbatrValid;

        hourlyBuf.addLast(tailBar);
        if (hourlyBuf.size() > HOURLY_BUF) hourlyBuf.pollFirst();
        recomputeHourlyState();
    }

    /** Reverses the last {@link #fireTailWithSave(OhlcCandle)} call. */
    private void rewindTailFire() {
        hAtrVal       = preTail_hAtrVal;
        hAtrCount     = preTail_hAtrCount;
        hAtrSeedSum   = preTail_hAtrSeedSum;
        prevHourlyCl  = preTail_prevHourlyCl;

        // hAtrBuf: fire always addLast()s one element; pollFirst() only if size was at PERIODS.
        if (!hAtrBuf.isEmpty()) hAtrBuf.pollLast();
        if (preTail_hAtrBuf_droppedHead != null) hAtrBuf.addFirst(preTail_hAtrBuf_droppedHead);

        // hLrBuf: fire addLast()s iff hAtrBuf was at PERIODS; pollFirst() iff hLrBuf was at PERIODS+1.
        if (preTail_hLrBuf_droppedHead != null) {
            // was full → fire dropped head AND added tail
            hLrBuf.pollLast();
            hLrBuf.addFirst(preTail_hLrBuf_droppedHead);
        } else {
            // wasn't full → fire may have just appended
            while (hLrBuf.size() > preTail_hLrBuf_size) hLrBuf.pollLast();
        }

        currentHourlyATR    = preTail_currentHourlyATR;
        currentHourlyLR     = preTail_currentHourlyLR;
        currentHourlyPRBATR = preTail_currentHourlyPRBATR;
        prevHourlyPRBATR    = preTail_prevHourlyPRBATR;
        hourlyState         = preTail_hourlyState;
        prbatrValid         = preTail_prbatrValid;
    }

    /**
     * Called once per completed hourly candle.  Advances the incremental
     * Wilder ATR (float32 at every step, matching AFL), updates hAtrBuf,
     * recomputes LR, updates hLrBuf, then recomputes PRBATR.
     *
     * AFL chain: hATR = ATR(145) → hLR = LinearReg(hATR, 145) → PRBATR = PercentRank(hLR, 145)
     * All float32 inside AFL → replicated here with float/float32 arithmetic.
     */
    private void recomputeHourlyState() {
        // ── 1. Incremental Wilder ATR (float32 each step) ────────────────────
        OhlcCandle h = hourlyBuf.peekLast();
        if (h == null) return;

        // Cast to float32 first — AFL stores OHLCV as float32, arithmetic is in float32
        float hHf = (float) h.high();
        float hLf = (float) h.low();
        float hCf = (float) h.close();
        float tr;
        if (Float.isNaN(prevHourlyCl)) {
            tr = hHf - hLf;
        } else {
            float hl  = hHf - hLf;
            float hpc = Math.abs(hHf - prevHourlyCl);
            float lpc = Math.abs(hLf - prevHourlyCl);
            tr = Math.max(hl, Math.max(hpc, lpc));
        }
        prevHourlyCl = hCf;

        hAtrCount++;
        // AFL ATR(PERIODS) seeding: SMA of TR[0..PERIODS-1] where TR[0] = H-L (no prevClose).
        // First non-null iHATR is at hourly bar #PERIODS (1-indexed) = bar index PERIODS-1.
        if (hAtrCount <= PERIODS) {
            hAtrSeedSum += tr;
            if (hAtrCount == PERIODS) {
                hAtrVal = (float)(hAtrSeedSum / PERIODS);   // seed: double avg → float32
            } else {
                return;   // not yet seeded
            }
        } else {
            hAtrVal = (float)(((double)hAtrVal * (PERIODS - 1) + (double)tr) / PERIODS);  // double intermediate → float32
        }
        currentHourlyATR = hAtrVal;
        hBarIdx++;

        // ── 2. Rolling ATR buffer (last PERIODS values for LR window) ─────────
        hAtrBuf.addLast(hAtrVal);
        if (hAtrBuf.size() > PERIODS) hAtrBuf.pollFirst();
        if (hAtrBuf.size() < PERIODS) return;  // need full window for LR

        // ── 3. LR of ATR (float32 arithmetic) ────────────────────────────────
        double[] atrArr = hAtrBuf.stream().mapToDouble(f -> (double) f).toArray();
        float lr = (float) IndicatorUtils.linearRegValueFloat(atrArr, PERIODS);
        if (Float.isNaN(lr)) return;
        currentHourlyLR = lr;

        // ── 4. Rolling LR buffer for PercentRank ─────────────────────────────
        // AFL PercentRank(LR, 145): compares against 145 PRIOR bars, divides by 145.
        // percentRank() requires n >= period+1 = 146 entries (145 prior + 1 current).
        hLrBuf.addLast(lr);
        if (hLrBuf.size() > PERIODS + 1) hLrBuf.pollFirst();
        if (hLrBuf.size() < PERIODS + 1) return;  // need 146 entries

        // ── 5. PercentRank(LR, PERIODS) ───────────────────────────────────────
        double[] lrArr = hLrBuf.stream().mapToDouble(f -> (double) f).toArray();
        double prbatr  = IndicatorUtils.percentRank(lrArr, PERIODS);
        if (Double.isNaN(prbatr)) return;

        prevHourlyPRBATR    = currentHourlyPRBATR;
        currentHourlyPRBATR = prbatr;
        hourlyState = (currentHourlyPRBATR > prevHourlyPRBATR || currentHourlyPRBATR >= 100.0) ? 1 : -1;
        prbatrValid = true;
    }

    /**
     * AFL: len = IIf(istate==-1 AND iPRBATR==0, len1,
     *               IIf(istate==-1 AND iPRBATR!=0, len2,
     *                   IIf(istate==1 AND iPRBATR==100, len3, len4)))
     *
     * When iPRBATR is null (AFL null), all comparisons with null evaluate to false/null
     * so the result falls through to len4. Java mirrors this with prbatrValid=false → LEN4.
     */
    private int computeLen() {
        if (!prbatrValid) return LEN4;
        if      (hourlyState == -1 && currentHourlyPRBATR == 0.0)   return LEN1;
        else if (hourlyState == -1)                                   return LEN2;
        else if (hourlyState ==  1 && currentHourlyPRBATR == 100.0)  return LEN3;
        else                                                           return LEN4;
    }

    /** LinearReg of last {@code len} VWAP values from the ring buffer.
     *  Returns NaN when fewer than {@code len} values are available, matching
     *  AFL's LinearReg(VWAP, len) which returns null when the window is short. */
    private double computeLvwap(int len) {
        if (vwapSize < len) return Double.NaN;
        // Compute linear regression directly on ring buffer (no copy, O(len) not O(size))
        int startIdx = (vwapHead + vwapSize - len + VWAP_BUF) % VWAP_BUF;
        double sumX = 0, sumY = 0, sumXY = 0, sumX2 = 0;
        for (int i = 0; i < len; i++) {
            double x = i;
            double y = vwapRing[(startIdx + i) % VWAP_BUF];
            if (Double.isNaN(y)) return Double.NaN;
            sumX += x; sumY += y; sumXY += x * y; sumX2 += x * x;
        }
        double denom = len * sumX2 - sumX * sumX;
        if (denom == 0) return sumY / len;
        double slope = (len * sumXY - sumX * sumY) / denom;
        double intercept = (sumY - slope * sumX) / len;
        return intercept + slope * (len - 1);
    }

    // ── Immutable snapshot of Phase-1 state ──────────────────────────────────
    private record ProcessSnapshot(
        int bar, String datetime, int date, int timenum,
        double open, double high, double low, double close, long volume,
        int barsSoFarToday, int startBarIndex, double todayVolume,
        double average, double vwap,
        int newday, double yvwap, int newmonth,
        int istate, double iPRBATR,
        int len, double lvwap,
        double atrIntraday, double ATR14,
        double frozenH4High, double frozenH4Low,
        double pctHour,
        double upper, double lower,
        boolean iBuyPos, boolean iShortPos,
        int iBuy2, int iShort2,
        double iBuy2High, double iShort2Low,
        int avoidOpen,
        boolean posLong, boolean posShort,
        double longEntryLevel, double shortEntryLevel,
        boolean lastWasBuy, boolean lastWasShort
    ) {}
}
