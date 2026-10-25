package com.nqpulse.strategy.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.execution.Signal;
import com.nqpulse.strategy.breakout.exec.BreakoutPositionManager.Position;
import com.nqpulse.strategy.breakout.exec.BreakoutTickReplay;
import com.nqpulse.strategy.breakout.exec.Trade;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveSessionCoreTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String SYMBOL = "NIFTY";

    @TempDir
    Path tempDir;

    /**
     * THE acceptance test for live mode: sixty synthetic trading days of ticks, played through the backtest
     * replay (bars close on the next bucket's first tick) and through the live core (bars close by the clock,
     * entry filter re-evaluated per tick) must produce identical trades — and enough of them to mean something.
     */
    @Test
    void sameTicksThroughLiveCoreAndBacktestReplayYieldIdenticalTrades() throws Exception {
        List<List<Tick>> days = syntheticDays(LocalDate.of(2025, 1, 6), 60, 7L);
        Path csv = tempDir.resolve("ticks.csv");
        writeCsv(csv, days);

        List<Trade> expected = BreakoutTickReplay.run(csv.toString(), SYMBOL, 15, false, 1.0);

        List<Signal> signals = new ArrayList<>();
        LiveSessionCore core = new LiveSessionCore(SYMBOL, 15, false, 1.0, signals::add);
        for (List<Tick> day : days) {
            for (Tick tick : day) {
                core.onTick(tick);
            }
            core.onClock(day.get(day.size() - 1).receivedAtMillis() + 20 * 60_000L);
        }

        assertFalse(expected.isEmpty(), "synthetic data produced no trades; the comparison would be vacuous");
        org.slf4j.LoggerFactory.getLogger(LiveSessionCoreTest.class).info(
                "EQUIVALENCE live core vs backtest replay: {} trades, {} signals, {} bars closed",
                expected.size(), signals.size(), core.status().barsClosed());
        assertEquals(expected, core.ledger().trades());
        assertTrue(signals.size() >= expected.size() * 2 - 1, "every trade needs an entry and an exit signal");
        assertEquals(0, core.status().ticksDropped());
    }

    /**
     * Slice 3a: warming up from 1-min BARS (a restart's history) must leave the core in the same position the
     * tick-by-tick path reaches, with the trades reconstructed by the bar-path convention.
     */
    @Test
    void warmUpFromOneMinuteBarsReconstructsThePositionTheTickPathReaches() {
        List<List<Tick>> days = syntheticDays(LocalDate.of(2025, 1, 6), 60, 7L);

        LiveSessionCore viaTicks = new LiveSessionCore(SYMBOL, 15, false, 1.0, s -> { });
        for (List<Tick> day : days) {
            for (Tick tick : day) {
                viaTicks.onTick(tick);
            }
        }
        LiveSessionCore viaBars = new LiveSessionCore(SYMBOL, 15, false, 1.0, s -> { });
        for (List<Tick> day : days) {
            for (com.nqpulse.dataprovider.backtest.Bar bar : oneMinuteBars(day)) {
                viaBars.warmUp(bar);
            }
        }

        org.slf4j.LoggerFactory.getLogger(LiveSessionCoreTest.class).info(
                "RECONSTRUCTION via ticks: {} trades, position {}; via 1-min bars: {} trades ({} reconstructed), position {}",
                viaTicks.ledger().trades().size(), viaTicks.status().position(),
                viaBars.ledger().trades().size(), viaBars.status().reconstructedTrades(), viaBars.status().position());
        assertTrue(viaBars.status().reconstructedTrades() > 0, "no trade was reconstructed from history");
        assertEquals(viaTicks.status().position(), viaBars.status().position());
        assertEquals(viaTicks.ledger().trades().size(), viaBars.ledger().trades().size());
        assertEquals(viaTicks.lastBar().iBuy2High(), viaBars.lastBar().iBuy2High());
        assertEquals(viaTicks.lastBar().iShort2Low(), viaBars.lastBar().iShort2Low());
    }

    @Test
    void clockClosesTheFormingBarAndLateTicksForItAreDropped() {
        LiveSessionCore core = new LiveSessionCore(SYMBOL, 15, false, 1.0, s -> { });
        long t0 = at(LocalDate.of(2025, 1, 6), 9, 15, 0);
        for (int s = 0; s < 14 * 60; s += 30) {
            core.onTick(tick(t0 + s * 1000L, 22000 + s * 0.01));
        }
        assertEquals(0, core.status().barsClosed());
        assertNotNull(core.forming());

        core.onClock(t0 + 15 * 60_000L + LiveSessionCore.CLOSE_GRACE_MS - 1);
        assertEquals(0, core.status().barsClosed(), "not yet: still inside the grace period");

        core.onClock(t0 + 15 * 60_000L + LiveSessionCore.CLOSE_GRACE_MS);
        assertEquals(1, core.status().barsClosed());
        assertNull(core.forming());
        assertEquals(t0 / 1000, core.lastBar().timeSeconds());

        core.onTick(tick(t0 + 14 * 60_000L + 59_000L, 22010));
        assertEquals(1, core.status().ticksDropped(), "a late tick for the closed bucket is dropped");
        assertNull(core.forming());

        core.onTick(tick(t0 + 15 * 60_000L + 5_000L, 22011));
        assertNotNull(core.forming());
        assertEquals(1, core.status().barsClosed(), "the new bucket's tick does not re-close anything");
    }

    @Test
    void olderTicksAreDroppedButSameSecondTicksAreKept() {
        LiveSessionCore core = new LiveSessionCore(SYMBOL, 15, false, 1.0, s -> { });
        long t = at(LocalDate.of(2025, 1, 6), 10, 0, 0);
        core.onTick(tick(t, 22000));
        core.onTick(tick(t - 1000, 21999));
        core.onTick(tick(t, 22001));
        core.onTick(tick(t + 1000, 22002));

        assertEquals(4, core.status().ticksSeen());
        assertEquals(1, core.status().ticksDropped());
        assertEquals(22002, core.forming().close());
        assertEquals(21999 < core.forming().low(), true, "the dropped tick never touched the bar");
    }

    @Test
    void warmUpBarsFeedTheSameAggregatorAndSkipDuplicates() {
        LiveSessionCore core = new LiveSessionCore(SYMBOL, 15, false, 1.0, s -> { });
        long t0 = at(LocalDate.of(2025, 1, 6), 9, 15, 0);
        for (int m = 0; m < 16; m++) {
            core.warmUp(new com.nqpulse.dataprovider.backtest.Bar(SYMBOL, t0 + m * 60_000L, t0 + (m + 1) * 60_000L,
                    22000, 22005, 21995, 22001, 100, 0));
        }
        core.warmUp(new com.nqpulse.dataprovider.backtest.Bar(SYMBOL, t0 + 15 * 60_000L, t0 + 16 * 60_000L,
                1, 1, 1, 1, 1, 0));

        assertEquals(16, core.status().warmBars(), "the duplicate minute was skipped");
        assertEquals(1, core.status().barsClosed(), "the 09:15 bar closed when the 09:30 minute arrived");
        core.onTick(tick(t0 + 15 * 60_000L + 30_000L, 22003));
        assertEquals(22005, core.forming().high(), "the 09:30 bucket already held the warm-up minute");
    }

    @Test
    void positionTransitionsMapToSignalLabelsInExecutionOrder() {
        assertEquals(List.of(), LiveSessionCore.transitions(Position.FLAT, Position.FLAT));
        assertEquals(List.of("BUY"), LiveSessionCore.transitions(Position.FLAT, Position.LONG));
        assertEquals(List.of("SHORT"), LiveSessionCore.transitions(Position.FLAT, Position.SHORT));
        assertEquals(List.of("SELL"), LiveSessionCore.transitions(Position.LONG, Position.FLAT));
        assertEquals(List.of("COVER"), LiveSessionCore.transitions(Position.SHORT, Position.FLAT));
        assertEquals(List.of("SELL", "SHORT"), LiveSessionCore.transitions(Position.LONG, Position.SHORT));
        assertEquals(List.of("COVER", "BUY"), LiveSessionCore.transitions(Position.SHORT, Position.LONG));
    }

    @Test
    void entryFilterOpensAtNineThirtyIst() {
        assertFalse(LiveSessionCore.entriesAllowed(at(LocalDate.of(2025, 1, 6), 9, 29, 59)));
        assertTrue(LiveSessionCore.entriesAllowed(at(LocalDate.of(2025, 1, 6), 9, 30, 0)));
        assertTrue(LiveSessionCore.entriesAllowed(at(LocalDate.of(2025, 1, 6), 15, 39, 0)));
    }

    private static Tick tick(long millis, double price) {
        return new Tick(SYMBOL, price, 0, 0, 0, 0, 0, 0, 50, 0, millis);
    }

    private static long at(LocalDate day, int h, int m, int s) {
        return ZonedDateTime.of(day, LocalTime.of(h, m, s), IST).toInstant().toEpochMilli();
    }

    /**
     * Weekday sessions 09:15:00–15:39:55, one tick every 5 s, a seeded random walk whose drift flips every
     * few days so breakouts in both directions occur; volume 50–500.
     */
    private static List<List<Tick>> syntheticDays(LocalDate start, int tradingDays, long seed) {
        Random rnd = new Random(seed);
        List<List<Tick>> days = new ArrayList<>();
        double price = 22000;
        double drift = 0.02;
        LocalDate day = start;
        while (days.size() < tradingDays) {
            if (day.getDayOfWeek().getValue() <= 5) {
                if (days.size() % 4 == 0) {
                    drift = (rnd.nextBoolean() ? 1 : -1) * (0.01 + rnd.nextDouble() * 0.04);
                }
                price += (rnd.nextDouble() - 0.5) * 120;
                List<Tick> ticks = new ArrayList<>();
                long t = at(day, 9, 15, 0);
                long end = at(day, 15, 39, 55);
                for (; t <= end; t += 5_000) {
                    price += drift + rnd.nextGaussian() * 2.2;
                    ticks.add(new Tick(SYMBOL, Math.round(price * 20) / 20.0, 0, 0, 0, 0, 0, 0,
                            50 + rnd.nextInt(451), 0, t));
                }
                days.add(ticks);
            }
            day = day.plusDays(1);
        }
        return days;
    }

    /** Rolls one day's ticks into 1-min OHLCV bars, the shape AccelPix history and the store deliver. */
    private static List<com.nqpulse.dataprovider.backtest.Bar> oneMinuteBars(List<Tick> day) {
        List<com.nqpulse.dataprovider.backtest.Bar> bars = new ArrayList<>();
        com.nqpulse.strategy.breakout.TickBarAdapter adapter = new com.nqpulse.strategy.breakout.TickBarAdapter(1);
        for (Tick tick : day) {
            com.nqpulse.dataprovider.backtest.Bar done = adapter.accept(tick);
            if (done != null) {
                bars.add(done);
            }
        }
        bars.add(adapter.flush());
        return bars;
    }

    private static void writeCsv(Path csv, List<List<Tick>> days) throws Exception {
        try (BufferedWriter w = Files.newBufferedWriter(csv)) {
            w.write("Ticker,Date,Time,Close,Volume\n");
            for (List<Tick> day : days) {
                for (Tick t : day) {
                    var ist = java.time.Instant.ofEpochMilli(t.receivedAtMillis()).atZone(IST);
                    w.write(SYMBOL + "," + ist.toLocalDate() + ","
                            + ist.toLocalTime().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")) + ".000,"
                            + String.format("%.2f", t.ltp()) + "," + t.volume() + "\n");
                }
            }
        }
    }
}
