package com.nqpulse.strategy.breakout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.nqpulse.dataprovider.backtest.Bar;

/**
 * Pins the two properties the scale-free redesign rests on. (1) Anchor equivalence: percent-of-lvwap offsets
 * derived from Candidate H at a reference price give exactly the Candidate H points when lvwap equals that
 * price, and scale linearly away from it. (2) HOMOGENEITY: with percent-mode bands, feeding the engine every
 * bar multiplied by α produces the IDENTICAL signal sequence with all price outputs multiplied by α — the
 * strategy behaves the same at NIFTY 10k and 100k. α=2 is exact in binary floating point (an exponent shift,
 * no mantissa change), so even the float32 hourly chain scales without rounding drift; this is also why the
 * "how does it behave at 50k/100k" experiments use α = 2 and 4.
 */
class BandParamsTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void percentModeEqualsCandidateHAtTheReferencePriceAndScalesLinearly() {
        BandParams pct = BandParams.percentOfCandidateH(16000, 1.0, 1.0);

        assertEquals(7.0, pct.upperOffset(0.5, 16000), 1e-9, "tier-1 upper at the anchor = Candidate H's 7");
        assertEquals(90.0, pct.lowerOffset(0.5, 16000), 1e-9, "tier-1 lower at the anchor = Candidate H's 90");
        assertEquals(14.0, pct.upperOffset(0.5, 32000), 1e-9, "doubled price → doubled offset");
        assertEquals(220.0, pct.upperOffset(Double.NaN, 32000), 1e-9, "NaN pct_hour falls to the widest tier");
        assertEquals(110.0, BandParams.CANDIDATE_H.upperOffset(Double.NaN, 32000), 1e-9,
                "points mode ignores price");
    }

    @Test
    void percentModeBandsMakeTheWholeEngineScaleInvariant() {
        BandParams pct = BandParams.percentOfCandidateH(1000, 1.0, 1.0);
        BreakoutEngine base = new BreakoutEngine(false, false, pct);
        BreakoutEngine scaled = new BreakoutEngine(false, false, pct);
        double alpha = 2.0;

        int signals = 0;
        for (Bar bar : stream()) {
            BarIndicators a = base.process(bar);
            BarIndicators b = scaled.process(scale(bar, alpha));

            assertEquals(a.buy(), b.buy());
            assertEquals(a.sell(), b.sell());
            assertEquals(a.shortSignal(), b.shortSignal());
            assertEquals(a.cover(), b.cover());
            assertEquals(a.iBuyPos(), b.iBuyPos());
            assertEquals(a.istate(), b.istate());
            assertEquals(a.len(), b.len());
            if (!Double.isNaN(a.iBuy2High())) {
                assertEquals(a.iBuy2High() * alpha, b.iBuy2High(), 1e-6, "levels scale with price");
            }
            if (!Double.isNaN(a.upper())) {
                assertEquals(a.upper() * alpha, b.upper(), 1e-6, "bands scale with price");
            }
            if (a.buy() || a.shortSignal()) {
                signals++;
            }
        }
        assertTrue(signals > 5, "the stream must actually trade for the invariance to mean anything");
    }

    /** Deterministic wiggly 15-min stream (40 days) that warms the regime and fires real signals. */
    private static List<Bar> stream() {
        List<Bar> bars = new ArrayList<>();
        ZonedDateTime day = ZonedDateTime.of(2024, 1, 1, 9, 15, 0, 0, IST);
        int i = 0;
        for (int d = 0; d < 40; d++) {
            for (int s = 0; s < 25; s++) {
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

    private static Bar scale(Bar b, double alpha) {
        return new Bar(b.symbol(), b.windowStart(), b.windowEnd(),
                b.open() * alpha, b.high() * alpha, b.low() * alpha, b.close() * alpha,
                b.volume(), b.tickCount());
    }
}
