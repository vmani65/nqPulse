package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.CsvTickProvider;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.TickBarAdapter;

/**
 * Layer-1 validation gate ({@code --mode=validate}): replays the tick CSV through the breakout engine, pairs
 * its signals into round-trip trades, and diffs them against the AmiBroker trade-report. It confirms our
 * entry timing, side and entry levels match AmiBroker before Layer 2 is built. Bounds the comparison to the
 * reference's date span (so our extra post-reference trades are not counted as mismatches). Writes a report
 * to {@code target/validation-report.txt} and logs the summary.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "validate")
public class ValidationRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ValidationRunner.class);
    private static final Path REPORT = Path.of("target", "validation-report.txt");

    private final ValidateProperties props;

    public ValidationRunner(ValidateProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("VALIDATE: reference={} ticks={} tf={}m literal={}",
                props.amiTradesPath(), props.tickCsvPath(), props.tf(), props.literal());

        List<AmiTrade> reference = AmiTradeListReader.read(Path.of(props.amiTradesPath()));
        long firstEntry = reference.get(0).entrySec();
        long lastEntry = reference.get(reference.size() - 1).entrySec();

        List<AmiTrade> ours = replayAndPair(lastEntry);
        ours.removeIf(t -> t.entrySec() < firstEntry || t.entrySec() > lastEntry);

        StringBuilder sb = new StringBuilder("Breakout Layer-1 validation vs AmiBroker (literal="
                + props.literal() + ")\n");
        for (long tolSec : new long[] {0L, 900L, 1800L}) {
            TradeComparison.Report report = TradeComparison.compare(reference, ours, tolSec, 1.0);
            sb.append("\n== entry tolerance ").append(tolSec / 60).append(" min ==\n")
                    .append(report.summary()).append("\n");
        }
        String text = sb.toString();
        writeReport(text);
        log.info("VALIDATE done:\n{}", text);
        System.exit(0);
    }

    /**
     * Replays ticks → operating bars → engine in parity mode (AmiBroker expandLast, so trades line up with the
     * AmiBroker reference), pairing buy/sell/short/cover into trades. Entry price is the breakout level the
     * engine rests the order at ({@code iBuy2High}/{@code iShort2Low}) — the same place AmiBroker fills entries;
     * exit price is left {@code NaN} because real tick fills are Layer 2 and not built yet.
     */
    private List<AmiTrade> replayAndPair(long stopAfterSec) {
        TickBarAdapter adapter = new TickBarAdapter(props.tf());
        BreakoutEngine engine = new BreakoutEngine(props.literal(), true);
        Pairing pairing = new Pairing();

        try (CsvTickProvider provider = new CsvTickProvider(props.tickCsvPath(), props.symbol())) {
            Tick tick;
            replay:
            while ((tick = provider.next()) != null) {
                Bar completed = adapter.accept(tick);
                if (completed == null) {
                    continue;
                }
                for (BarIndicators ind : engine.processParity(completed)) {
                    pairing.onBar(ind);
                    if (ind.timeSeconds() > stopAfterSec && pairing.idle()) {
                        break replay;
                    }
                }
            }
            for (BarIndicators ind : engine.flushParity()) {
                pairing.onBar(ind);
            }
        }
        return pairing.trades;
    }

    /**
     * Accumulates round-trip trades from the per-bar signal stream: exits are taken before entries on a bar, an
     * entry records the breakout level as its price, and only one position per side is held at a time.
     */
    private static final class Pairing {
        private final List<AmiTrade> trades = new ArrayList<>();
        private boolean inLong;
        private boolean inShort;
        private long longEntry;
        private double longLevel;
        private long shortEntry;
        private double shortLevel;

        void onBar(BarIndicators ind) {
            long sec = ind.timeSeconds();
            if (inLong && ind.sell()) {
                trades.add(new AmiTrade(true, longEntry, longLevel, sec, Double.NaN));
                inLong = false;
            }
            if (inShort && ind.cover()) {
                trades.add(new AmiTrade(false, shortEntry, shortLevel, sec, Double.NaN));
                inShort = false;
            }
            if (!inLong && ind.buy()) {
                inLong = true;
                longEntry = sec;
                longLevel = ind.iBuy2High();
            }
            if (!inShort && ind.shortSignal()) {
                inShort = true;
                shortEntry = sec;
                shortLevel = ind.iShort2Low();
            }
        }

        boolean idle() {
            return !inLong && !inShort;
        }
    }

    private static void writeReport(String text) {
        try {
            Files.createDirectories(REPORT.getParent());
            Files.writeString(REPORT, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write validation report", e);
        }
    }
}
