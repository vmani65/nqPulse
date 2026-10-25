package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * The guarantees {@link BreakoutEngine#preview} gives, per the tick-oracle-decoded semantics:
 * (1) previewing — any number of times, with any partial bar states, under either semantics variant — leaves
 * the engine's committed stream bit-for-bit identical to an engine that never previewed; (2) preview matches
 * {@link BreakoutEngine#process} on every field NOT downstream of the 15-min hold (VWAP/ATR chains and the
 * hourly regime); and (3) the hold itself: intrabar {@code h_hour}/{@code l_hour} keep the last COMPLETED
 * 15-min period's HHV/LLV (AmiBroker's expandLast never paints a period until it completes), while the
 * committed path includes the bar's own period. The bar stream spans 40 trading days so the hourly regime
 * chain is fully warm — the guarantees are exercised through live regime turnover, not just warmup.
 */
class BreakoutEnginePreviewTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int BARS_PER_DAY = 25;
    private static final int DAYS = 40;

    /** Deterministic wiggly 15-min bar stream: 25 bars/day on the 09:15 grid with price swings that cross bands. */
    private static List<Bar> stream() {
        List<Bar> bars = new ArrayList<>();
        ZonedDateTime day = ZonedDateTime.of(2024, 1, 1, 9, 15, 0, 0, IST);
        int i = 0;
        for (int d = 0; d < DAYS; d++) {
            for (int s = 0; s < BARS_PER_DAY; s++) {
                long start = day.plusDays(d).plusMinutes(15L * s).toInstant().toEpochMilli();
                double mid = 1000 + 60 * Math.sin(i * 0.21) + 25 * Math.sin(i * 0.047) + (i % 13);
                double open = mid - 2 + (i % 5);
                double close = mid + 3 - (i % 7);
                double high = Math.max(open, close) + 4;
                double low = Math.min(open, close) - 4;
                bars.add(new Bar("NIFTY", start, start + 900_000, open, high, low, close, 1000 + (i % 90) * 10, 1));
                i++;
            }
        }
        return bars;
    }

    /** A partial (still-forming) variant of a bar: same bucket, narrower range, different close and volume. */
    private static Bar partial(Bar full, int step) {
        double close = full.open() + (full.close() - full.open()) * step / 3.0;
        double high = Math.max(full.open(), close) + step;
        double low = Math.min(full.open(), close) - 1;
        return new Bar(full.symbol(), full.windowStart(), full.windowEnd(),
                full.open(), high, low, close, full.volume() / 3 * (step + 1), 1);
    }

    @Test
    void previewNeverMutatesTheCommittedStream() {
        BreakoutEngine previewing = new BreakoutEngine();
        BreakoutEngine control = new BreakoutEngine();

        for (Bar bar : stream()) {
            previewing.preview(partial(bar, 0));
            previewing.preview(partial(bar, 1));
            previewing.previewPartialHour(partial(bar, 2));
            previewing.previewPartialHour(bar);
            previewing.preview(bar);
            assertEquals(control.process(bar), previewing.process(bar),
                    "processing after previews must match an engine that never previewed");
        }
    }

    /**
     * Preview matches the committed evaluation everywhere the decoded semantics say they coincide: the
     * VWAP/ATR chains always; the hourly regime on every bar EXCEPT an hour-final slot, where the committed
     * bar closes its hour (own-hour regime) while the forming bar must still hold the prior hour's.
     */
    @Test
    void previewMatchesProcessOutsideTheHoldAndHourClose() {
        BreakoutEngine engine = new BreakoutEngine();

        for (Bar bar : stream()) {
            boolean hourFinal = (bar.windowStart() / 60_000 % 60 + 5 * 60 + 30) % 60 == 15;
            BarIndicators pre = engine.preview(bar);
            BarIndicators real = engine.process(bar);
            assertEquals(real.vwap(), pre.vwap());
            assertEquals(real.yVwap(), pre.yVwap());
            assertEquals(real.atrIntraday(), pre.atrIntraday());
            assertEquals(real.atr14(), pre.atr14());
            if (!hourFinal) {
                assertEquals(real.hourlyAtr(), pre.hourlyAtr());
                assertEquals(real.hourlyLr(), pre.hourlyLr());
                assertEquals(real.istate(), pre.istate());
                assertEquals(real.iPRBATR(), pre.iPRBATR());
                assertEquals(real.len(), pre.len());
                assertEquals(real.lvwap(), pre.lvwap());
            }
        }
    }

    /**
     * The regime a committed bar carries is exactly what the NEXT forming bar holds — including across an
     * hour close, which pins the own-hour advance at the :15 bar: the committed :15 bar and the forming :30
     * bar both carry the hour that just completed. The old one-bar-late rule fails this (the :15 bar carried
     * the prior hour while the next preview already saw the new one).
     */
    @Test
    void committedBarAndNextFormingBarAgreeOnTheRegime() {
        BreakoutEngine engine = new BreakoutEngine();
        BarIndicators prev = null;
        for (Bar bar : stream()) {
            BarIndicators pre = engine.preview(bar);
            if (prev != null && !Double.isNaN(prev.hourlyAtr()) && !Double.isNaN(pre.hourlyAtr())) {
                assertEquals(prev.hourlyAtr(), pre.hourlyAtr(),
                        "a forming bar holds exactly the regime the previous committed bar carries");
                assertEquals(prev.istate(), pre.istate());
            }
            prev = engine.process(bar);
        }
    }

    @Test
    void previewHoldsThePriorFifteenMinWindowWhileProcessIncludesTheBar() {
        BreakoutEngine engine = new BreakoutEngine();
        ZonedDateTime open = ZonedDateTime.of(2024, 1, 1, 9, 15, 0, 0, IST);
        for (int i = 0; i < 5; i++) {
            long start = open.plusMinutes(15L * i).toInstant().toEpochMilli();
            engine.process(new Bar("NIFTY", start, start + 900_000, 100, 101, 99, 100, 1000, 1));
        }
        long start = open.plusMinutes(15L * 5).toInstant().toEpochMilli();
        Bar spike = new Bar("NIFTY", start, start + 900_000, 100, 200, 50, 150, 500, 1);

        BarIndicators pre = engine.preview(spike);
        BarIndicators real = engine.process(spike);

        assertEquals(101.0, pre.hHour(), "intrabar h_hour holds the last completed period's HHV");
        assertEquals(99.0, pre.lHour(), "intrabar l_hour holds the last completed period's LLV");
        assertEquals(200.0, real.hHour(), "the committed bar's own period includes it");
        assertEquals(50.0, real.lHour());
    }

    @Test
    void previewWorksInLiteralMode() {
        BreakoutEngine previewing = new BreakoutEngine(true);
        BreakoutEngine control = new BreakoutEngine(true);

        for (Bar bar : stream()) {
            previewing.preview(partial(bar, 1));
            assertEquals(control.process(bar), previewing.process(bar));
        }
    }

    @Test
    void previewOnParityEngineIsRejected() {
        BreakoutEngine parity = new BreakoutEngine(false, true);
        Bar bar = stream().get(0);
        assertThrows(IllegalStateException.class, () -> parity.preview(bar));
        assertThrows(IllegalStateException.class, () -> parity.previewPartialHour(bar));
    }
}
