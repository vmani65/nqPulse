package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.DbTickProvider;
import com.nqpulse.strategy.breakout.BandParams;
import com.nqpulse.strategy.breakout.BarAggregator;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.exec.SignalPairing;

/**
 * The AmiBroker-style parameter sweep ({@code --mode=optimize}), in scale-free space. Loads the full 1-min
 * history once (2011-2024, NIFTY ~4.6k→26k — a 5x price range), aggregates to 15-min bars, then scores every
 * (upperScale × lowerScale) multiple of the Candidate-H offset shape expressed as percent-of-lvwap. Each
 * combo runs a fresh engine + level-fill pairing on its own thread (combos are independent — embarrassingly
 * parallel) and is scored on the in-sample window AND everything outside it, so the ranking exposes
 * overfitting instead of hiding it. A {@code points} baseline row (the original fixed-point Candidate H) is
 * scored alongside for comparison. Writes {@code target/optimize-results.csv} and logs the top table ranked
 * by in-sample net/maxDD (min-trades gated), with out-of-sample beside it.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "optimize")
public class OptimizeRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(OptimizeRunner.class);
    private static final Path REPORT = Path.of("target", "optimize-results.csv");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** One scored combo: the two grid knobs (NaN = the fixed-point baseline) and both windows' scorecards. */
    record Row(double upperScale, double lowerScale, TradeStats is, TradeStats oos) {
    }

    private final OptimizeProperties props;

    public OptimizeRunner(OptimizeProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) throws InterruptedException, ExecutionException {
        long t0 = System.currentTimeMillis();
        List<Bar> bars = loadBars();
        long isStart = LocalDate.parse(props.isStart()).atStartOfDay(IST).toEpochSecond();
        long isEnd = LocalDate.parse(props.isEnd()).plusDays(1).atStartOfDay(IST).toEpochSecond();
        log.info("OPTIMIZE: {} 15-min bars loaded in {}s, IS window {}..{}",
                bars.size(), (System.currentTimeMillis() - t0) / 1000, props.isStart(), props.isEnd());

        List<double[]> grid = new ArrayList<>();
        grid.add(new double[]{Double.NaN, Double.NaN});
        for (double u = props.upperMin(); u <= props.upperMax() + 1e-9; u += props.upperStep()) {
            for (double l = props.lowerMin(); l <= props.lowerMax() + 1e-9; l += props.lowerStep()) {
                grid.add(new double[]{round2(u), round2(l)});
            }
        }

        int threads = props.threads() > 0 ? props.threads() : Runtime.getRuntime().availableProcessors();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<Row>> futures = new ArrayList<>();
        for (double[] combo : grid) {
            futures.add(pool.submit(() -> score(bars, combo[0], combo[1], isStart, isEnd)));
        }
        List<Row> rows = new ArrayList<>();
        for (Future<Row> f : futures) {
            rows.add(f.get());
        }
        pool.shutdown();

        writeCsv(rows);
        log.info("OPTIMIZE done: {} combos on {} threads in {}s\n{}",
                grid.size(), threads, (System.currentTimeMillis() - t0) / 1000, topTable(rows));
        System.exit(0);
    }

    /** Streams the 1-min DB once and rolls it into 15-min bars, held in memory and shared by every combo. */
    private List<Bar> loadBars() {
        List<Bar> bars = new ArrayList<>(90_000);
        BarAggregator agg = new BarAggregator(15);
        try (DbTickProvider provider = new DbTickProvider(props.dbPath(), props.symbol())) {
            Bar oneMin;
            while ((oneMin = provider.next()) != null) {
                Bar done = agg.accept(oneMin);
                if (done != null) {
                    bars.add(done);
                }
            }
            Bar tail = agg.flush();
            if (tail != null) {
                bars.add(tail);
            }
        }
        return bars;
    }

    /** Runs one combo over the shared bars (NaN scales = the fixed-point Candidate H baseline) and scores both windows. */
    private Row score(List<Bar> bars, double upperScale, double lowerScale, long isStart, long isEnd) {
        BandParams params = Double.isNaN(upperScale)
                ? BandParams.CANDIDATE_H
                : BandParams.percentOfCandidateH(props.referencePrice(), upperScale, lowerScale);
        BreakoutEngine engine = new BreakoutEngine(false, false, params);
        SignalPairing pairing = new SignalPairing();
        for (Bar bar : bars) {
            pairing.onBar(engine.process(bar));
        }
        TradeStats is = TradeStats.of(pairing.trades(), isStart, isEnd, props.costPerTrade());
        TradeStats oosBefore = TradeStats.of(pairing.trades(), Long.MIN_VALUE, isStart, props.costPerTrade());
        TradeStats oosAfter = TradeStats.of(pairing.trades(), isEnd, Long.MAX_VALUE, props.costPerTrade());
        return new Row(upperScale, lowerScale, is, merge(oosBefore, oosAfter));
    }

    /** Combines the pre- and post-window out-of-sample scorecards into one (drawdowns are per-segment maxima). */
    private static TradeStats merge(TradeStats a, TradeStats b) {
        int trades = a.trades() + b.trades();
        double net = a.netPoints() + b.netPoints();
        double maxDd = Math.max(a.maxDrawdown(), b.maxDrawdown());
        double winPct = trades == 0 ? 0
                : (a.winPct() * a.trades() + b.winPct() * b.trades()) / trades;
        double pf = Double.isInfinite(a.profitFactor()) || Double.isInfinite(b.profitFactor())
                ? Math.min(a.profitFactor(), b.profitFactor())
                : (a.profitFactor() * a.trades() + b.profitFactor() * b.trades()) / Math.max(1, trades);
        return new TradeStats(trades, net, pf, winPct, maxDd, maxDd > 0 ? net / maxDd : 0);
    }

    private String topTable(List<Row> rows) {
        StringBuilder sb = new StringBuilder(String.format(
                "%-8s %-8s | %6s %9s %6s %6s %8s %7s | %6s %9s %7s%n",
                "upScale", "loScale", "trades", "netIS", "pfIS", "win%", "maxDD", "net/DD", "tradesO", "netOOS", "net/DDo"));
        Row baseline = rows.get(0);
        sb.append(format(baseline, "POINTS-BASELINE"));
        rows.stream()
                .skip(1)
                .filter(r -> r.is().trades() >= props.minTrades())
                .sorted(Comparator.comparingDouble((Row r) -> r.is().netOverDd()).reversed())
                .limit(20)
                .forEach(r -> sb.append(format(r, null)));
        return sb.toString();
    }

    private static String format(Row r, String label) {
        return String.format("%-8s %-8s | %6d %9.0f %6.2f %6.1f %8.0f %7.2f | %6d %9.0f %7.2f%n",
                label != null ? label : String.format("%.2f", r.upperScale()),
                label != null ? "" : String.format("%.2f", r.lowerScale()),
                r.is().trades(), r.is().netPoints(), r.is().profitFactor(), r.is().winPct(),
                r.is().maxDrawdown(), r.is().netOverDd(),
                r.oos().trades(), r.oos().netPoints(), r.oos().netOverDd());
    }

    private static void writeCsv(List<Row> rows) {
        StringBuilder sb = new StringBuilder(
                "upperScale,lowerScale,isTrades,isNet,isPf,isWinPct,isMaxDd,isNetOverDd,"
                + "oosTrades,oosNet,oosPf,oosWinPct,oosMaxDd,oosNetOverDd\n");
        for (Row r : rows) {
            sb.append(String.format("%s,%s,%d,%.2f,%.4f,%.2f,%.2f,%.4f,%d,%.2f,%.4f,%.2f,%.2f,%.4f%n",
                    Double.isNaN(r.upperScale()) ? "points" : String.format("%.2f", r.upperScale()),
                    Double.isNaN(r.lowerScale()) ? "points" : String.format("%.2f", r.lowerScale()),
                    r.is().trades(), r.is().netPoints(), r.is().profitFactor(), r.is().winPct(),
                    r.is().maxDrawdown(), r.is().netOverDd(),
                    r.oos().trades(), r.oos().netPoints(), r.oos().profitFactor(), r.oos().winPct(),
                    r.oos().maxDrawdown(), r.oos().netOverDd()));
        }
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write optimize results", e);
        }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
