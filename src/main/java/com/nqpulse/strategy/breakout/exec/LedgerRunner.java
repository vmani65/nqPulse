package com.nqpulse.strategy.breakout.exec;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.strategy.breakout.BandParams;

/**
 * Layer-2 trade-ledger run ({@code --mode=ledger}): streams the tick CSV through the LIVE breakout engine
 * (no look-ahead) and the {@link BreakoutPositionManager}, then writes the round-trip trades with their REAL
 * tick fill prices. This is where Layer 1 (levels/regime per closed bar) and Layer 2 (tick fills) finally run
 * together; the next slice reconciles the ledger against AmiBroker.
 *
 * <p><b>Execution model.</b> Each closed bar arms orders for the <i>next</i> bar from that just-closed bar's
 * Layer-1 output ({@code onBarClose}), then every tick is matched against them ({@code onTick}). The tick that
 * closes a bar is the first tick of the next, so orders are armed before it is matched — no look-ahead. The
 * live engine is used (not parity) because parity's expandLast needs future bars and cannot price fills in
 * real time. Writes {@code target/trade-ledger.txt} and logs the summary, then exits.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "ledger")
public class LedgerRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LedgerRunner.class);
    private static final Path REPORT = Path.of("target", "trade-ledger.txt");
    private static final Path TRADES = Path.of("target", "backtest-trades.txt");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ENGLISH);
    private static final DateTimeFormatter TLIST =
            DateTimeFormatter.ofPattern("d-MMM-yy h:mm:ss a", Locale.ENGLISH);

    private final LedgerProperties props;

    public LedgerRunner(LedgerProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        BandParams bands = bandParams();
        log.info("LEDGER: ticks={} tf={}m literal={} stopLossAtr={} bands={}",
                props.tickCsvPath(), props.tf(), props.literal(), props.stopLossAtr(),
                props.bandOffsets() == null || props.bandOffsets().isBlank() ? "CANDIDATE_H" : props.bandOffsets());

        TradeLedger ledger = new TradeLedger();
        BreakoutTickReplay
                .run(props.tickCsvPath(), props.symbol(), props.tf(), props.literal(), props.stopLossAtr(), bands)
                .forEach(ledger::add);
        write(REPORT, render(ledger));
        write(TRADES, tradeList(ledger));
        log.info("LEDGER done:\n{}", ledger.summary().format());
        System.exit(0);
    }

    /**
     * Band offsets for the run: blank {@code bandOffsets} = the original fixed-point Candidate H; otherwise
     * eight comma-separated values (ua,ub,uc,ud,la,lb,lc,ld) — quoted as points at {@code bandReferencePrice}
     * when {@code bandPercent} is true (converted to percent-of-lvwap), else raw points.
     */
    private BandParams bandParams() {
        if (props.bandOffsets() == null || props.bandOffsets().isBlank()) {
            return BandParams.CANDIDATE_H;
        }
        String[] p = props.bandOffsets().split(",");
        double k = props.bandPercent() ? 100.0 / props.bandReferencePrice() : 1.0;
        return new BandParams(
                Double.parseDouble(p[0].trim()) * k, Double.parseDouble(p[1].trim()) * k,
                Double.parseDouble(p[2].trim()) * k, Double.parseDouble(p[3].trim()) * k,
                Double.parseDouble(p[4].trim()) * k, Double.parseDouble(p[5].trim()) * k,
                Double.parseDouble(p[6].trim()) * k, Double.parseDouble(p[7].trim()) * k,
                props.bandPercent());
    }

    /** Detailed ledger CSV: real tick fills AND the trigger levels (idealised fills), per trade, plus the summary. */
    private static String render(TradeLedger ledger) {
        StringBuilder sb = new StringBuilder("Breakout Layer-2 trade ledger\n");
        sb.append("side,entryTime,entryPrice,entryLevel,exitTime,exitPrice,exitLevel,reason,realPts,idealPts\n");
        for (Trade t : ledger.trades()) {
            sb.append(String.format("%s,%s,%.2f,%.2f,%s,%.2f,%.2f,%s,%.2f,%.2f%n",
                    t.isLong() ? "LONG" : "SHORT",
                    stamp(t.entryMillis()), t.entryPrice(), t.entryLevel(),
                    stamp(t.exitMillis()), t.exitPrice(), t.exitLevel(),
                    t.reason(), TradeLedger.points(t), TradeLedger.idealizedPoints(t)));
        }
        sb.append("\n== summary ==\n").append(ledger.summary().format()).append("\n");
        return sb.toString();
    }

    /**
     * The plain trade list in the requested format: Side<TAB>entry<TAB>exit<TAB>entryPrice<TAB>exitPrice.
     * Times and prices are the REAL tick fills (second-level fill time, actual traded price) — the actual
     * execution, not the idealised level fill. The per-trade signal levels and the slippage vs these real
     * fills are in the detailed trade-ledger.txt for verification.
     */
    private static String tradeList(TradeLedger ledger) {
        StringBuilder sb = new StringBuilder();
        for (Trade t : ledger.trades()) {
            sb.append(t.isLong() ? "Long" : "Short").append('\t')
                    .append(tlist(t.entryMillis())).append('\t')
                    .append(tlist(t.exitMillis())).append('\t')
                    .append(px(t.entryPrice())).append('\t')
                    .append(px(t.exitPrice())).append('\n');
        }
        return sb.toString();
    }

    private static String stamp(long millis) {
        return Instant.ofEpochMilli(millis).atZone(IST).format(STAMP);
    }

    private static String tlist(long millis) {
        return Instant.ofEpochMilli(millis).atZone(IST).format(TLIST);
    }

    /** Price with trailing zeros stripped (5719.50 -> 5719.5, 5491.25 -> 5491.25), matching the requested format. */
    private static String px(double price) {
        return BigDecimal.valueOf(price).stripTrailingZeros().toPlainString();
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
