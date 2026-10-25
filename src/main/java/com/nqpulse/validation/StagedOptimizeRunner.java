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
import com.nqpulse.strategy.breakout.exec.BarLevelReplay;
import com.nqpulse.strategy.breakout.exec.SignalPairing;

/**
 * The regime-targeted staged exhaustive sweep ({@code --mode=optimize-staged}), owner-specified: every
 * parameter steps one-by-one through its grid, in the order the data says matters. Stage 1 walks the FULL
 * cartesian grid of the dominant offsets — {@code ua}/{@code la} (tier 1, active 95-98% of bars) and
 * {@code ud}/{@code ld} (tier 4, the crash bars) — with tiers 2-3 pinned at Candidate-H values (active on
 * ~2-5% of bars, refined later rather than multiplying the space). Stage 2 takes the {@code topK} eligible
 * Stage-1 winners and walks the full {@code ub}×{@code uc}×{@code lb}×{@code lc} grid around each. All
 * offsets are percent-of-lvwap (grids quoted as points at the reference price), trades fill AT the levels
 * with zero slippage per the owner's instruction, and the churn guard is the eligibility band: in-sample
 * trades/month within the configured range and win% above the floor. Ranking = in-sample net/maxDD among
 * eligible rows; the 2024 holdout is REPORTED beside every row but never used for selection (no leakage).
 * Writes every scored row to {@code target/optimize-staged.csv} and logs the top table.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "optimize-staged")
public class StagedOptimizeRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(StagedOptimizeRunner.class);
    private static final Path REPORT = Path.of("target", "optimize-staged.csv");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** One full offset set, in points at the reference price. */
    record Combo(double ua, double ub, double uc, double ud, double la, double lb, double lc, double ld) {
    }

    /** One scored combo: both windows' scorecards, the activity rate, and which stage produced it. */
    record Row(Combo c, TradeStats is, TradeStats holdout, double tradesPerMonth, int stage) {
    }

    private final StagedOptimizeProperties props;
    private long hoEndSec = Long.MAX_VALUE;

    public StagedOptimizeRunner(StagedOptimizeProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) throws InterruptedException, ExecutionException {
        long t0 = System.currentTimeMillis();
        long barsFromSec = LocalDate.parse(props.barsFrom()).atStartOfDay(IST).toEpochSecond();
        long isStartSec = LocalDate.parse(props.isStart()).atStartOfDay(IST).toEpochSecond();
        long isEndSec = LocalDate.parse(props.isEnd()).plusDays(1).atStartOfDay(IST).toEpochSecond();
        hoEndSec = props.hoEnd() == null || props.hoEnd().isBlank()
                ? Long.MAX_VALUE
                : LocalDate.parse(props.hoEnd()).plusDays(1).atStartOfDay(IST).toEpochSecond();
        double months = (isEndSec - isStartSec) / 86_400.0 / 30.44;
        List<Bar> bars = loadBars(barsFromSec);

        List<Double> uaG = grid(props.uaGrid());
        List<Double> udG = grid(props.udGrid());
        List<Double> laG = grid(props.laGrid());
        List<Double> ldG = grid(props.ldGrid());
        int stage1 = uaG.size() * udG.size() * laG.size() * ldG.size();
        log.info("OPTIMIZE-STAGED: {} bars from {} | IS {}..{} ({} months) | stage1 grid {}x{}x{}x{} = {} combos",
                bars.size(), props.barsFrom(), props.isStart(), props.isEnd(), Math.round(months),
                uaG.size(), udG.size(), laG.size(), ldG.size(), stage1);

        int threads = props.threads() > 0 ? props.threads() : Runtime.getRuntime().availableProcessors();
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        List<Row> rows = new ArrayList<>();
        rows.add(score(bars, new Combo(7, 40, 40, 110, 90, 80, 50, 70), isStartSec, isEndSec, months, 0));

        List<Future<Row>> futures = new ArrayList<>(stage1);
        for (double ua : uaG) {
            for (double ud : udG) {
                for (double la : laG) {
                    for (double ld : ldG) {
                        Combo c = new Combo(ua, 40, 40, ud, la, 80, 50, ld);
                        futures.add(pool.submit(() -> score(bars, c, isStartSec, isEndSec, months, 1)));
                    }
                }
            }
        }
        for (Future<Row> f : futures) {
            rows.add(f.get());
        }
        log.info("stage 1 done: {} combos in {}s, eligible {}", stage1,
                (System.currentTimeMillis() - t0) / 1000, rows.stream().filter(this::eligible).count());

        List<Row> seeds = rows.stream()
                .filter(r -> r.stage() == 1 && eligible(r))
                .sorted(Comparator.comparingDouble((Row r) -> r.is().netOverDd()).reversed())
                .limit(props.topK())
                .toList();
        List<Double> ubG = grid(props.ubGrid());
        List<Double> ucG = grid(props.ucGrid());
        List<Double> lbG = grid(props.lbGrid());
        List<Double> lcG = grid(props.lcGrid());
        List<Future<Row>> stage2 = new ArrayList<>();
        for (Row seed : seeds) {
            for (double ub : ubG) {
                for (double uc : ucG) {
                    for (double lb : lbG) {
                        for (double lc : lcG) {
                            Combo c = new Combo(seed.c().ua(), ub, uc, seed.c().ud(),
                                    seed.c().la(), lb, lc, seed.c().ld());
                            stage2.add(pool.submit(() -> score(bars, c, isStartSec, isEndSec, months, 2)));
                        }
                    }
                }
            }
        }
        for (Future<Row> f : stage2) {
            rows.add(f.get());
        }
        pool.shutdown();

        writeCsv(rows);
        log.info("OPTIMIZE-STAGED done: {} total combos in {}s\n{}",
                rows.size(), (System.currentTimeMillis() - t0) / 1000, topTable(rows));
        System.exit(0);
    }

    /** Parses a {@code min:max:step} grid definition into its values (inclusive of max within FP slack). */
    static List<Double> grid(String spec) {
        String[] p = spec.split(":");
        double min = Double.parseDouble(p[0]);
        double max = Double.parseDouble(p[1]);
        double step = Double.parseDouble(p[2]);
        List<Double> out = new ArrayList<>();
        for (double v = min; v <= max + 1e-9; v += step) {
            out.add(Math.round(v * 100.0) / 100.0);
        }
        return out;
    }

    private boolean eligible(Row r) {
        return r.tradesPerMonth() >= props.minTradesPerMonth()
                && r.tradesPerMonth() <= props.maxTradesPerMonth()
                && r.is().winPct() >= props.minWinPct();
    }

    /**
     * Runs one combo over the shared bars and scores IS + holdout. Accounting is the owner's spec via
     * {@link BarLevelReplay}: the real position-manager lifecycle at bar resolution, every fill AT its
     * trigger level with zero slippage — entries at breakout levels, protective stops at the STOP level,
     * reverses at the opposite level; only session gaps fill at the gapped price.
     */
    private Row score(List<Bar> bars, Combo c, long isStartSec, long isEndSec, double months, int stage) {
        double k = 100.0 / props.referencePrice();
        BandParams params = new BandParams(
                c.ua() * k, c.ub() * k, c.uc() * k, c.ud() * k,
                c.la() * k, c.lb() * k, c.lc() * k, c.ld() * k,
                true);
        BreakoutEngine engine = new BreakoutEngine(false, false, params);
        List<SignalPairing.Round> rounds = BarLevelReplay.run(bars, engine, 1.0).stream()
                .map(t -> new SignalPairing.Round(t.isLong(),
                        t.entryMillis() / 1000, t.entryPrice(), t.exitMillis() / 1000, t.exitPrice()))
                .toList();
        TradeStats is = TradeStats.of(rounds, isStartSec, isEndSec, 0);
        TradeStats holdout = TradeStats.of(rounds, isEndSec, hoEndSec, 0);
        return new Row(c, is, holdout, is.trades() / months, stage);
    }

    /** Streams the 1-min DB from the warm-up date and rolls it into the shared 15-min bar list. */
    private List<Bar> loadBars(long fromSec) {
        List<Bar> bars = new ArrayList<>(60_000);
        BarAggregator agg = new BarAggregator(15);
        try (DbTickProvider provider = new DbTickProvider(props.dbPath(), props.symbol())) {
            Bar oneMin;
            while ((oneMin = provider.next()) != null) {
                if (oneMin.windowStart() / 1000 < fromSec) {
                    continue;
                }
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

    private String topTable(List<Row> rows) {
        StringBuilder sb = new StringBuilder(String.format(
                "%2s | %5s %4s %4s %5s | %5s %4s %4s %5s | %5s %6s %9s %5s %5s %7s %7s | %9s %7s%n",
                "st", "ua", "ub", "uc", "ud", "la", "lb", "lc", "ld",
                "tr/mo", "trIS", "netIS", "pfIS", "win%", "ddIS", "net/DD", "net2024", "nDD24"));
        sb.append(format(rows.get(0)));
        rows.stream()
                .skip(1)
                .filter(this::eligible)
                .sorted(Comparator.comparingDouble((Row r) -> r.is().netOverDd()).reversed())
                .limit(25)
                .forEach(r -> sb.append(format(r)));
        return sb.toString();
    }

    private static String format(Row r) {
        return String.format(
                "%2d | %5.0f %4.0f %4.0f %5.0f | %5.0f %4.0f %4.0f %5.0f | %5.1f %6d %9.0f %5.2f %5.1f %7.0f %7.2f | %9.0f %7.2f%n",
                r.stage(), r.c().ua(), r.c().ub(), r.c().uc(), r.c().ud(),
                r.c().la(), r.c().lb(), r.c().lc(), r.c().ld(),
                r.tradesPerMonth(), r.is().trades(), r.is().netPoints(), r.is().profitFactor(),
                r.is().winPct(), r.is().maxDrawdown(), r.is().netOverDd(),
                r.holdout().netPoints(), r.holdout().netOverDd());
    }

    private void writeCsv(List<Row> rows) {
        StringBuilder sb = new StringBuilder(
                "stage,ua,ub,uc,ud,la,lb,lc,ld,tradesPerMonth,eligible,"
                + "isTrades,isNet,isPf,isWinPct,isMaxDd,isNetOverDd,"
                + "hoTrades,hoNet,hoPf,hoWinPct,hoMaxDd,hoNetOverDd\n");
        for (Row r : rows) {
            sb.append(String.format(
                    "%d,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.2f,%s,%d,%.1f,%.4f,%.2f,%.1f,%.4f,%d,%.1f,%.4f,%.2f,%.1f,%.4f%n",
                    r.stage(), r.c().ua(), r.c().ub(), r.c().uc(), r.c().ud(),
                    r.c().la(), r.c().lb(), r.c().lc(), r.c().ld(),
                    r.tradesPerMonth(), eligible(r),
                    r.is().trades(), r.is().netPoints(), r.is().profitFactor(), r.is().winPct(),
                    r.is().maxDrawdown(), r.is().netOverDd(),
                    r.holdout().trades(), r.holdout().netPoints(), r.holdout().profitFactor(),
                    r.holdout().winPct(), r.holdout().maxDrawdown(), r.holdout().netOverDd()));
        }
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write staged optimize results", e);
        }
    }
}
