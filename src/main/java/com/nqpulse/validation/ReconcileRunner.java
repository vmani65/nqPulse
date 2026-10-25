package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.strategy.breakout.exec.BreakoutTickReplay;
import com.nqpulse.strategy.breakout.exec.Trade;

/**
 * Layer-2 reconciliation gate ({@code --mode=reconcile}): replays the tick CSV through the Layer-2 pipeline to
 * get our real-fill trades, then diffs them against the AmiBroker trade list via {@link TradeReconciliation}.
 * Entries should largely align (the same breakout levels) while the EXIT prices diverge on purpose — ours at
 * the real tick, AmiBroker's at its stale opposite-breakout level — which is the slippage the rewrite exposes.
 * Our trades are bounded to the reference's date span so post-reference trades are not counted as unmatched.
 * Writes {@code target/reconcile-report.txt} and logs the summary, then exits.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "reconcile")
public class ReconcileRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReconcileRunner.class);
    private static final Path REPORT = Path.of("target", "reconcile-report.txt");
    private static final Path TRADES = Path.of("target", "reconcile-trades.csv");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH);

    private final ReconcileProperties props;

    public ReconcileRunner(ReconcileProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("RECONCILE: ref={} ticks={} tf={}m literal={} stopLossAtr={} entryTol={}s exitTol={}s",
                props.amiTradesPath(), props.tickCsvPath(), props.tf(), props.literal(),
                props.stopLossAtr(), props.entryTolSec(), props.exitTolSec());

        List<AmiTrade> reference = AmiTradeListReader.read(Path.of(props.amiTradesPath()));
        long firstEntry = reference.get(0).entrySec();
        long lastEntry = reference.get(reference.size() - 1).entrySec();

        List<Trade> ours = BreakoutTickReplay.run(
                        props.tickCsvPath(), props.symbol(), props.tf(), props.literal(), props.stopLossAtr())
                .stream()
                .filter(t -> t.entryMillis() / 1000 >= firstEntry && t.entryMillis() / 1000 <= lastEntry)
                .toList();

        TradeReconciliation.Report report =
                TradeReconciliation.reconcile(reference, ours, props.entryTolSec(), props.exitTolSec());
        String text = "Breakout Layer-2 reconciliation vs AmiBroker (literal=" + props.literal() + ")\n\n"
                + report.summary() + "\n";
        write(REPORT, text);
        write(TRADES, tradesCsv(report));
        log.info("RECONCILE done:\n{}", text);
        System.exit(0);
    }

    /** The per-trade CSV: each matched pair, AmiBroker vs ours, with the exit diff and same-trade flag. */
    private static String tradesCsv(TradeReconciliation.Report report) {
        StringBuilder sb = new StringBuilder(
                "side,amiEntry,amiEntryPx,amiExit,amiExitPx,amiPts,ourEntry,ourEntryPx,ourExit,ourExitPx,"
                + "ourReason,exitDiff,sameTrade,pointsGap\n");
        for (TradeReconciliation.Row r : report.rows()) {
            sb.append(String.format("%s,%s,%.2f,%s,%.2f,%.2f,%s,%.2f,%s,%.2f,%s,%+.2f,%s,%+.2f%n",
                    r.isLong() ? "LONG" : "SHORT",
                    stamp(r.amiEntrySec()), r.amiEntry(), stamp(r.amiExitSec()), r.amiExit(), r.amiPoints(),
                    stamp(r.ourEntrySec()), r.ourEntry(), stamp(r.ourExitSec()), r.ourExit(), r.ourReason(),
                    r.exitDiff(), r.exitAligned() ? "yes" : "no", r.pointsGap()));
        }
        return sb.toString();
    }

    private static String stamp(long sec) {
        return Instant.ofEpochSecond(sec).atZone(IST).format(STAMP);
    }

    private static void write(Path path, String text) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write " + path, e);
        }
    }
}
