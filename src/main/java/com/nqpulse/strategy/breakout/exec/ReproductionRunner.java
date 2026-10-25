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

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.CsvTickProvider;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.TickBarAdapter;
import com.nqpulse.validation.AmiBarLogReader;

/**
 * Faithful AmiBroker reproduction ({@code --mode=reproduce}): runs the breakout engine in PARITY mode
 * (AmiBroker's within-period expandLast, so positions track AmiBroker) and pairs its {@code Buy/Sell/Short/
 * Cover} signals into trades priced at the LEVELS ({@link SignalPairing}) — AmiBroker's exact fill method, no
 * ticks and no slippage. Writes the trade list to {@code target/backtest-trades.txt} in the requested format
 * (Side&lt;TAB&gt;entry&lt;TAB&gt;exit&lt;TAB&gt;entryPrice&lt;TAB&gt;exitPrice, {@code d-MMM-yy h:mm:ss a}).
 * Reuses {@code nqpulse.ledger.*} config (tick CSV, symbol, tf, literal); the stop-loss param is unused here.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "reproduce")
public class ReproductionRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReproductionRunner.class);
    private static final Path TRADES = Path.of("target", "amibroker-reproduction.txt");
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("d-MMM-yy h:mm:ss a", Locale.ENGLISH);

    private final LedgerProperties props;

    public ReproductionRunner(LedgerProperties props) {
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean fromBarLog = props.barLogPath() != null && !props.barLogPath().isBlank();
        log.info("REPRODUCE (level fills): source={} literal={}",
                fromBarLog ? props.barLogPath() : props.tickCsvPath(), props.literal());

        SignalPairing pairing = fromBarLog ? replayBarLog() : replayTicks();
        write(tradeList(pairing));
        log.info("REPRODUCE done: {} trades written to {}", pairing.trades().size(), TRADES);
        System.exit(0);
    }

    /**
     * Drives the LIVE engine (oracle-validated hour-close rule; matches AmiBroker's array ~100%) with the
     * AmiBroker per-bar log's OWN bars — identical input to AmiBroker, so the paired trade list is a pure
     * strategy-logic comparison against an AmiBroker backtest of the same variant/periodicity/database.
     */
    private SignalPairing replayBarLog() {
        BreakoutEngine engine = new BreakoutEngine(props.literal(), false);
        SignalPairing pairing = new SignalPairing();
        long windowMillis = props.tf() * 60_000L;
        for (AmiBarLogReader.Row row : AmiBarLogReader.read(Path.of(props.barLogPath()))) {
            long start = row.timeSec() * 1000L;
            Bar bar = new Bar(props.symbol(), start, start + windowMillis,
                    row.cols().get("open"), row.cols().get("high"),
                    row.cols().get("low"), row.cols().get("close"),
                    (long) (double) row.cols().get("volume"), 0);
            pairing.onBar(engine.process(bar));
        }
        return pairing;
    }

    /** Streams ticks → 15-min bars → PARITY engine → {@link SignalPairing}; the parity emit order is time order. */
    private SignalPairing replayTicks() {
        TickBarAdapter adapter = new TickBarAdapter(props.tf());
        BreakoutEngine engine = new BreakoutEngine(props.literal(), true);
        SignalPairing pairing = new SignalPairing();

        try (CsvTickProvider provider = new CsvTickProvider(props.tickCsvPath(), props.symbol())) {
            Tick tick;
            while ((tick = provider.next()) != null) {
                Bar completed = adapter.accept(tick);
                if (completed != null) {
                    for (BarIndicators ind : engine.processParity(completed)) {
                        pairing.onBar(ind);
                    }
                }
            }
            for (BarIndicators ind : engine.flushParity()) {
                pairing.onBar(ind);
            }
        }
        return pairing;
    }

    private static String tradeList(SignalPairing pairing) {
        StringBuilder sb = new StringBuilder();
        for (SignalPairing.Round t : pairing.trades()) {
            if (Double.isNaN(t.entryPrice()) || Double.isNaN(t.exitPrice())) {
                continue;
            }
            sb.append(t.isLong() ? "Long" : "Short").append('\t')
                    .append(stamp(t.entrySec())).append('\t')
                    .append(stamp(t.exitSec())).append('\t')
                    .append(px(t.entryPrice())).append('\t')
                    .append(px(t.exitPrice())).append('\n');
        }
        return sb.toString();
    }

    private static String stamp(long sec) {
        return Instant.ofEpochSecond(sec).atZone(IST).format(STAMP);
    }

    private static String px(double price) {
        return BigDecimal.valueOf(price).stripTrailingZeros().toPlainString();
    }

    private static void write(String text) {
        try {
            Files.createDirectories(TRADES.getParent());
            Files.writeString(TRADES, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write trade list", e);
        }
    }
}
