package com.nqpulse.strategy.backtest.swingmaster;

/**
 * One row of the Java replay log — field names and column order match the
 * AmiBroker AFL PrintVariableLog exactly so the two CSVs can be diff'd
 * column-by-column.
 *
 * AFL header (from printVariableLogs):
 * bar,datetime,date,timenum,open,high,low,close,volume,
 * bars_so_far_today,startbar,today_volume,average,vwap,newday,yvwap,newmonth,
 * istate,iPRBATR,len,lvwap,atrIntraday,ATR14,
 * _h4_exp,_l4_exp,h_hour,l_hour,diff_hour,mid_hour,pct_hour,flag,
 * upper,lower,
 * iBuy,iShort,iBuyPos,iShortPos,iBuy2,iShort2,iBuy2High,iShort2Low,
 * avoid_opening_vol,
 * Buy_s1,Short_s1,Sell_s1,Cover_s1,
 * StopLong,StopShort,BuyRef_forStop,ShortRef_forStop,
 * Sell_s2,Cover_s2,
 * Buy_s3,Sell_s3,Short_s3,Cover_s3,
 * BuyPrice,ShortPrice,SellPrice,CoverPrice,
 * Buy_final,Sell_final,Short_final,Cover_final,
 * PosLong,PosShort,flipShortToLong,flipLongToShort
 */
public record SwingBarLogEntry(

    // ── Bar identification ────────────────────────────────────────────────────
    int    bar,              // sequential bar index (0-based)
    String datetime,         // "2024/01/15 09:15:00"  (AFL DateTimeToStr format)
    int    date,             // DateNum  e.g. 20240115
    int    timenum,          // TimeNum  e.g. 91500

    // ── OHLCV ────────────────────────────────────────────────────────────────
    double open, double high, double low, double close,
    long   volume,

    // ── Intraday accumulators ─────────────────────────────────────────────────
    int    bars_so_far_today,   // 1-based count of 1-min bars since 09:15 today
    int    startbar,            // bar-index of the 09:15 bar for today
    double today_volume,        // sum(volume) from 09:15 to this bar inclusive
    double average,             // (H+L+C)/3
    double vwap,                // running daily VWAP
    int    newday,              // 1 if first bar of this trading day
    double yvwap,               // previous day's closing VWAP
    int    newmonth,            // 1 if first bar of this calendar month

    // ── Hourly ATR regime ─────────────────────────────────────────────────────
    int    istate,              //  1 = expanding,  -1 = contracting
    double iPRBATR,             // PercentRank(LinearReg(ATR(145),145),145) on hourly bars
    // Diagnostic: hourly ATR and LR (expanded to 1-min) for comparison with AFL iHATR/iHLR
    double iHATR,               // current hourly Wilder ATR(145) value
    double iHLR,                // current hourly LinearReg(ATR(145),145) value

    // ── Adaptive LR length + centre line ─────────────────────────────────────
    int    len,
    double lvwap,               // LinearReg(VWAP, len)

    // ── Volatility ────────────────────────────────────────────────────────────
    double atrIntraday,         // ATR(1) = TR of the last completed 15-min bar
    double ATR14,               // ATR(14) on completed 15-min bars

    // ── 15-min / hourly range (pctHour) ──────────────────────────────────────
    double _h4_exp,             // highest high of last 4 completed 15-min bars
    double _l4_exp,             // lowest  low  of last 4 completed 15-min bars
    double h_hour,              // = _h4_exp
    double l_hour,              // = _l4_exp
    double diff_hour,           // h_hour - l_hour
    double mid_hour,            // (h_hour + l_hour) / 2
    double pct_hour,            // 100 * diff_hour / mid_hour
    int    flag,                // 1 if pct_hour <= VOL_T3  (1.3)

    // ── Bands ─────────────────────────────────────────────────────────────────
    double upper,
    double lower,

    // ── Regime detection ──────────────────────────────────────────────────────
    int    iBuy,                // barsSinceLowerTouch > barsSinceUpperCross ? 1 : 0
    int    iShort,              // 1 - iBuy
    int    iBuyPos,             // Flip(iBuy, iShort) — persistent regime flag
    int    iShortPos,           // 1 - iBuyPos
    int    iBuy2,               // 1 on the bar that iBuyPos just flipped bull
    int    iShort2,             // 1 on the bar that iBuyPos just flipped bear
    double iBuy2High,           // breakout level for long entry
    double iShort2Low,          // breakout level for short entry

    // ── Time filter ───────────────────────────────────────────────────────────
    int    avoid_opening_vol,   // 1 if timenum < 093000

    // ── Stage 1 signals (raw, before stop / ExRem) ───────────────────────────
    int    Buy_s1,              // iBuyPos AND H > iBuy2High AND !avoid_opening_vol
    int    Short_s1,            // iShortPos AND L < iShort2Low AND !avoid_opening_vol
    int    Sell_s1,             // = Short_s1
    int    Cover_s1,            // = Buy_s1

    // ── Stop logic ───────────────────────────────────────────────────────────
    int    StopLong,            // L <= longEntryRef - ATR14*2
    int    StopShort,           // H >= shortEntryRef + ATR14*2
    double BuyRef_forStop,      // ValueWhen(Buy, iBuy2High)  = longEntryLevel
    double ShortRef_forStop,    // ValueWhen(Short, iShort2Low) = shortEntryLevel

    // ── Stage 2 signals (after stop rewrite) ─────────────────────────────────
    int    Sell_s2,             // Short_s1 OR StopLong
    int    Cover_s2,            // Buy_s1 OR StopShort

    // ── Stage 3 signals (after first ExRem) ──────────────────────────────────
    int    Buy_s3,
    int    Sell_s3,
    int    Short_s3,
    int    Cover_s3,

    // ── Entry prices ─────────────────────────────────────────────────────────
    double BuyPrice,            // ValueWhen(Buy, iBuy2High)
    double ShortPrice,          // ValueWhen(Short, iShort2Low)
    double SellPrice,           // = ShortPrice
    double CoverPrice,          // = BuyPrice

    // ── Final signals (after second ExRem) ───────────────────────────────────
    int    Buy_final,
    int    Sell_final,
    int    Short_final,
    int    Cover_final,

    // ── Position state ────────────────────────────────────────────────────────
    int    PosLong,
    int    PosShort,
    int    flipShortToLong,     // Ref(PosShort,-1) AND Buy_final
    int    flipLongToShort      // Ref(PosLong,-1)  AND Short_final

) {
    public static String csvHeader() {
        return "bar,datetime,date,timenum" +
               ",open,high,low,close,volume" +
               ",bars_so_far_today,startbar,today_volume,average,vwap,newday,yvwap,newmonth" +
               ",istate,iPRBATR,iHATR,iHLR" +
               ",len,lvwap" +
               ",atrIntraday,ATR14" +
               ",_h4_exp,_l4_exp,h_hour,l_hour,diff_hour,mid_hour,pct_hour,flag" +
               ",upper,lower" +
               ",iBuy,iShort,iBuyPos,iShortPos,iBuy2,iShort2,iBuy2High,iShort2Low" +
               ",avoid_opening_vol" +
               ",Buy_s1,Short_s1,Sell_s1,Cover_s1" +
               ",StopLong,StopShort,BuyRef_forStop,ShortRef_forStop" +
               ",Sell_s2,Cover_s2" +
               ",Buy_s3,Sell_s3,Short_s3,Cover_s3" +
               ",BuyPrice,ShortPrice,SellPrice,CoverPrice" +
               ",Buy_final,Sell_final,Short_final,Cover_final" +
               ",PosLong,PosShort,flipShortToLong,flipLongToShort";
    }

    public String toCsvRow() {
        return bar + "," + datetime + "," + date + "," + timenum +
               "," + f4(open) + "," + f4(high) + "," + f4(low) + "," + f4(close) + "," + volume +
               "," + bars_so_far_today + "," + startbar + "," + f4(today_volume) +
               "," + f6(average) + "," + f6(vwap) + "," + newday + "," + f6(yvwap) + "," + newmonth +
               "," + istate + "," + f6(iPRBATR) + "," + f6(iHATR) + "," + f6(iHLR) +
               "," + len + "," + f6(lvwap) +
               "," + f6(atrIntraday) + "," + f6(ATR14) +
               "," + f4(_h4_exp) + "," + f4(_l4_exp) +
               "," + f4(h_hour) + "," + f4(l_hour) +
               "," + f6(diff_hour) + "," + f6(mid_hour) + "," + f8(pct_hour) + "," + flag +
               "," + f4(upper) + "," + f4(lower) +
               "," + iBuy + "," + iShort + "," + iBuyPos + "," + iShortPos +
               "," + iBuy2 + "," + iShort2 +
               "," + f4(iBuy2High) + "," + f4(iShort2Low) +
               "," + avoid_opening_vol +
               "," + Buy_s1 + "," + Short_s1 + "," + Sell_s1 + "," + Cover_s1 +
               "," + StopLong + "," + StopShort +
               "," + f4(BuyRef_forStop) + "," + f4(ShortRef_forStop) +
               "," + Sell_s2 + "," + Cover_s2 +
               "," + Buy_s3 + "," + Sell_s3 + "," + Short_s3 + "," + Cover_s3 +
               "," + f4(BuyPrice) + "," + f4(ShortPrice) + "," + f4(SellPrice) + "," + f4(CoverPrice) +
               "," + Buy_final + "," + Sell_final + "," + Short_final + "," + Cover_final +
               "," + PosLong + "," + PosShort + "," + flipShortToLong + "," + flipLongToShort;
    }

    // ── Formatters matching AFL StrFormat precision ───────────────────────────
    private static String f4(double v) { return Double.isNaN(v) ? "0.0000" : String.format("%.4f", v); }
    private static String f6(double v) { return Double.isNaN(v) ? "0.000000" : String.format("%.6f", v); }
    private static String f8(double v) { return Double.isNaN(v) ? "0.00000000" : String.format("%.8f", v); }
}
