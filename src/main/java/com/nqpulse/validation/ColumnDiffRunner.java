package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * Layer-1 column-diff gate ({@code --mode=diff}): rebuilds each operating-timeframe bar straight from the
 * AmiBroker per-bar log, feeds it through {@link BreakoutEngine}, and grades our per-bar output against the
 * log field-by-field via {@link ColumnDiff}. Because the engine is fed the log's own OHLCV, the 15-min bars
 * are identical to AmiBroker's, so any divergence is in the engine's math (regime/levels/signals), not bar
 * building — and the report names the first field that breaks, on the first bar it breaks. Writes
 * {@code target/column-diff-report.txt} and logs the summary, then exits.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "diff")
public class ColumnDiffRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ColumnDiffRunner.class);
    private static final Path REPORT = Path.of("target", "column-diff-report.txt");

    private final DiffProperties props;

    public ColumnDiffRunner(DiffProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("DIFF: log={} tf={}m literal={} parity={} warmupBars={}",
                props.logPath(), props.tf(), props.literal(), props.parity(), props.warmupBars());

        List<AmiBarLogReader.Row> rows = AmiBarLogReader.read(Path.of(props.logPath()));
        List<BarIndicators> ours = replay(rows);

        ColumnDiff.Report report = ColumnDiff.compare(ours, rows, props.warmupBars());
        String text = "Breakout Layer-1 COLUMN diff vs AmiBroker per-bar log (literal=" + props.literal() + ")\n"
                + "log: " + props.logPath() + "\n\n" + report.summary()
                + iBuyOnsets(ours, rows, props.warmupBars(), 30);
        writeReport(text);
        log.info("DIFF done:\n{}", text);
        System.exit(0);
    }

    /**
     * Rebuilds the engine input bar from each log row's OHLCV and runs the engine, collecting one snapshot per
     * bar. In parity mode the engine batches each hour at its close and {@link BreakoutEngine#flushParity}
     * drains the final hour, so the collected list is still one-per-input-bar and in time order.
     */
    private List<BarIndicators> replay(List<AmiBarLogReader.Row> rows) {
        BreakoutEngine engine = new BreakoutEngine(props.literal(), props.parity());
        long windowMillis = props.tf() * 60_000L;
        List<BarIndicators> out = new ArrayList<>(rows.size());
        for (AmiBarLogReader.Row row : rows) {
            long start = row.timeSec() * 1000L;
            Bar bar = new Bar(
                    props.symbol(), start, start + windowMillis,
                    row.cols().get("open"), row.cols().get("high"),
                    row.cols().get("low"), row.cols().get("close"),
                    (long) (double) row.cols().get("volume"), 0);
            if (props.parity()) {
                out.addAll(engine.processParity(bar));
            } else {
                out.add(engine.process(bar));
            }
        }
        if (props.parity()) {
            out.addAll(engine.flushParity());
        }
        return out;
    }

    /**
     * The regime-flip hunt: for each post-warmup bar where our raw {@code iBuy} first diverges from
     * AmiBroker's (an onset — the previous bar agreed), dump the two {@code Cross} comparisons' inputs and
     * margins on the onset bar and the bar before. {@code Cross(lower, Low)} fires when {@code lower} moves
     * from ≤{@code Low} to >{@code Low}; {@code Cross(C, upper)} when {@code C} moves from ≤{@code upper} to
     * >{@code upper} — so a tiny band difference at a knife-edge flips the event. Margins near zero indicate
     * float32 band arithmetic; large margins indicate a structural bug.
     */
    private static String iBuyOnsets(List<BarIndicators> ours, List<AmiBarLogReader.Row> ami, int warmupBars, int cap) {
        StringBuilder sb = new StringBuilder("\n== iBuy divergence onsets (cross-margin context) ==\n");
        int n = Math.min(ours.size(), ami.size());
        boolean prevMismatch = false;
        int shown = 0;
        int total = 0;
        for (int i = 1; i < n; i++) {
            double amiIBuy = ami.get(i).cols().getOrDefault("iBuy", Double.NaN);
            boolean mismatch = !Double.isNaN(amiIBuy) && (amiIBuy > 0.5) != ours.get(i).iBuy();
            if (mismatch && !prevMismatch && i >= warmupBars) {
                total++;
                if (shown < cap) {
                    shown++;
                    sb.append(onsetLine(i, ours, ami));
                }
            }
            prevMismatch = mismatch;
        }
        sb.append(String.format("total onsets (post-warmup): %d, shown: %d%n", total, shown));
        return sb.toString();
    }

    private static String onsetLine(int i, List<BarIndicators> ours, List<AmiBarLogReader.Row> ami) {
        BarIndicators cur = ours.get(i);
        BarIndicators prev = ours.get(i - 1);
        Map<String, Double> a = ami.get(i).cols();
        Map<String, Double> ap = ami.get(i - 1).cols();
        return String.format(
                "bar %d @ %d  iBuy ours=%d ami=%.0f%n"
                + "  prev: Low-lower ours=%+.4f ami=%+.4f | C-upper ours=%+.4f ami=%+.4f%n"
                + "  cur : Low-lower ours=%+.4f ami=%+.4f | C-upper ours=%+.4f ami=%+.4f%n",
                i, ami.get(i).timeSec(), cur.iBuy() ? 1 : 0, a.get("iBuy"),
                prev.low() - prev.lower(), ap.get("low") - ap.get("lower"),
                prev.close() - prev.upper(), ap.get("close") - ap.get("upper"),
                cur.low() - cur.lower(), a.get("low") - a.get("lower"),
                cur.close() - cur.upper(), a.get("close") - a.get("upper"));
    }

    private static void writeReport(String text) {
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write column-diff report", e);
        }
    }
}
