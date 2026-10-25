package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;

/**
 * The intrabar semantics decoder ({@code --mode=tickdiff}). Grades {@link BreakoutEngine#preview} against
 * the per-tick AmiBroker oracle captured by {@code breakout_printTickLogs.afl} — WITHOUT any tick data:
 * every AFL value is a pure function of the bar arrays, and each oracle {@code T} row carries the forming
 * bar's exact OHLCV, so the engine is warmed on AmiBroker's OWN completed bars (the per-bar log) and each
 * snapshot is previewed from a bar rebuilt straight from the oracle row. Any divergence is therefore pure
 * engine semantics — no bar-building or tick-source noise.
 *
 * <p>Each {@code T} snapshot is evaluated under BOTH candidate hourly semantics — {@code A}
 * ({@link BreakoutEngine#preview}: the last CLOSED hour's regime, live-causal) and {@code B}
 * ({@link BreakoutEngine#previewPartialHour}: the PARTIAL forming hour's regime) — and mismatches are
 * tallied per field, split by whether the forming bar sits in its hour's FINAL 15-min slot (where
 * AmiBroker's expandLast may repaint the partial period). The split is what decides between live-causal,
 * always-repaint, and repaint-only-on-the-hour-final-slot. {@code F} rows (frozen finals) are diffed
 * against the committed {@code process} path as a regression guard. Writes
 * {@code target/tick-diff-report.txt}.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "tickdiff")
public class TickDiffRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(TickDiffRunner.class);
    private static final Path REPORT = Path.of("target", "tick-diff-report.txt");
    private static final long IST_OFFSET_SEC = 19_800;
    private static final int SAMPLE_CAP = 8;

    /** Mismatch tallies for one field across all T snapshots (split by hour-final slot) and all F rows. */
    private static final class Tally {
        int aMiss;
        int bMiss;
        int aMissHourFinal;
        int bMissHourFinal;
        int fMiss;
    }

    private final TickDiffProperties props;

    public TickDiffRunner(TickDiffProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("TICKDIFF: tickLog={} barLog={} literal={} minBarCount={}",
                props.tickLogPath(), props.barLogPath(), props.literal(), props.minBarCount());

        List<AmiBarLogReader.Row> barLog = AmiBarLogReader.read(Path.of(props.barLogPath()));
        List<TickLogReader.TickRow> oracle = new ArrayList<>(
                TickLogReader.read(Path.of(props.tickLogPath()), props.minBarCount()));
        oracle.sort(Comparator.comparingLong(TickLogReader.TickRow::timeSec)
                .thenComparingLong(TickLogReader.TickRow::seq));

        String report = diff(barLog, oracle);
        write(report);
        log.info("TICKDIFF done:\n{}", report);
        System.exit(0);
    }

    /**
     * Streams the engine through the per-bar log in time order, pausing at every oracle snapshot: T rows are
     * previewed (both semantics) on the engine's state BEFORE the forming bar; F rows are diffed against the
     * committed output of processing that bar. Stale rows (a second chart session re-snapshotting a bar the
     * engine has already committed) are counted and skipped rather than corrupting the stream.
     */
    private String diff(List<AmiBarLogReader.Row> barLog, List<TickLogReader.TickRow> oracle) {
        BreakoutEngine engine = new BreakoutEngine(props.literal(), false);
        Map<String, Tally> tallies = new LinkedHashMap<>();
        for (ColumnDiff.FieldSpec spec : ColumnDiff.FIELDS) {
            tallies.put(spec.name(), new Tally());
        }

        int barPos = 0;
        long lastProcessedSec = Long.MIN_VALUE;
        BarIndicators lastProcessed = null;
        int tRows = 0;
        int tRowsHourFinal = 0;
        int tRowsSemanticsDiverge = 0;
        int tRowsSemanticsDivergeHourFinal = 0;
        int fRows = 0;
        int fRowsWithoutBar = 0;
        int staleRows = 0;
        List<String> samples = new ArrayList<>();

        for (TickLogReader.TickRow row : oracle) {
            if (row.isFinal()) {
                while (barPos < barLog.size() && barLog.get(barPos).timeSec() <= row.timeSec()) {
                    AmiBarLogReader.Row lb = barLog.get(barPos++);
                    lastProcessed = engine.process(barFrom(lb.timeSec(), lb.cols()));
                    lastProcessedSec = lb.timeSec();
                }
                if (lastProcessedSec == row.timeSec() && lastProcessed != null) {
                    fRows++;
                    for (ColumnDiff.FieldDiff d : ColumnDiff.diffBar(lastProcessed, row.cols())) {
                        tallies.get(d.field()).fMiss++;
                    }
                } else {
                    fRowsWithoutBar++;
                }
                continue;
            }

            if (row.timeSec() <= lastProcessedSec) {
                staleRows++;
                continue;
            }
            while (barPos < barLog.size() && barLog.get(barPos).timeSec() < row.timeSec()) {
                AmiBarLogReader.Row lb = barLog.get(barPos++);
                lastProcessed = engine.process(barFrom(lb.timeSec(), lb.cols()));
                lastProcessedSec = lb.timeSec();
            }
            Bar forming = barFrom(row.timeSec(), row.cols());
            BarIndicators a = engine.preview(forming);
            BarIndicators b = engine.previewPartialHour(forming);
            boolean hourFinal = hourFinalSlot(row.timeSec());
            tRows++;
            if (hourFinal) {
                tRowsHourFinal++;
            }
            boolean diverged = a.istate() != b.istate()
                    || !ColumnDiff.matches(a.iPRBATR(), b.iPRBATR(), 1e-9)
                    || a.len() != b.len();
            if (diverged) {
                tRowsSemanticsDiverge++;
                if (hourFinal) {
                    tRowsSemanticsDivergeHourFinal++;
                }
            }
            boolean sampled = false;
            for (ColumnDiff.FieldSpec spec : ColumnDiff.FIELDS) {
                double ami = row.cols().getOrDefault(spec.logColumn(), Double.NaN);
                boolean aOk = ColumnDiff.matches(spec.extractor().apply(a), ami, spec.tol());
                boolean bOk = ColumnDiff.matches(spec.extractor().apply(b), ami, spec.tol());
                Tally t = tallies.get(spec.name());
                if (!aOk) {
                    t.aMiss++;
                    if (hourFinal) {
                        t.aMissHourFinal++;
                    }
                    if (!sampled && samples.size() < SAMPLE_CAP) {
                        samples.add(String.format("seq=%d time=%d slot=%s field=%s A=%.6f B=%.6f ami=%.6f",
                                row.seq(), row.timeSec(), hourFinal ? "HOUR-FINAL" : "mid-hour", spec.name(),
                                spec.extractor().apply(a), spec.extractor().apply(b), ami));
                        sampled = true;
                    }
                }
                if (!bOk) {
                    t.bMiss++;
                    if (hourFinal) {
                        t.bMissHourFinal++;
                    }
                }
            }
        }

        StringBuilder sb = new StringBuilder("TICK-LEVEL ORACLE DIFF — forming-bar semantics decode\n");
        sb.append(String.format("bar log rows=%d   oracle: T=%d (hour-final slot %d)   F=%d (no matching bar %d)   stale=%d%n",
                barLog.size(), tRows, tRowsHourFinal, fRows, fRowsWithoutBar, staleRows));
        sb.append(String.format("T rows where semantics A/B even differ: %d (of which hour-final: %d)%n%n",
                tRowsSemanticsDiverge, tRowsSemanticsDivergeHourFinal));
        sb.append(String.format("%-16s %28s %28s %10s%n",
                "field", "A-miss all/hourFinal", "B-miss all/hourFinal", "F-miss"));
        for (ColumnDiff.FieldSpec spec : ColumnDiff.FIELDS) {
            Tally t = tallies.get(spec.name());
            sb.append(String.format("%-16s %19d / %-8d %19d / %-8d %8d%n",
                    spec.name(), t.aMiss, t.aMissHourFinal, t.bMiss, t.bMissHourFinal, t.fMiss));
        }
        if (!samples.isEmpty()) {
            sb.append("\n== first A-mismatch samples ==\n");
            samples.forEach(s -> sb.append("  ").append(s).append('\n'));
        }
        return sb.toString();
    }

    /** Rebuilds an engine-input bar from a log row's OHLCV columns (works for both bar-log and oracle rows). */
    private Bar barFrom(long timeSec, Map<String, Double> cols) {
        long start = timeSec * 1000L;
        return new Bar(props.symbol(), start, start + 900_000L,
                cols.get("open"), cols.get("high"), cols.get("low"), cols.get("close"),
                (long) (double) cols.get("volume"), 0);
    }

    /** True when the bar starting at this time is the LAST 15-min slot of its :30-anchored hourly bucket. */
    static boolean hourFinalSlot(long barStartSec) {
        long istSec = barStartSec + IST_OFFSET_SEC;
        long hourStart = Math.floorDiv(istSec - 1800, 3600) * 3600 + 1800;
        return istSec - hourStart == 2700;
    }

    private static void write(String text) {
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write tick-diff report", e);
        }
    }
}
