package com.nqpulse.strategy.live;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.DbTickProvider;
import com.nqpulse.dataprovider.live.AccelpixHistoryClient;
import com.nqpulse.dataprovider.live.AccelpixTickProvider;
import com.nqpulse.dataprovider.live.LiveProperties;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.dataprovider.store.DataProperties;
import com.nqpulse.execution.SignalListener;
import com.nqpulse.web.LiveStatus;

import jakarta.annotation.PreDestroy;

/**
 * Live mode's driver ({@code --mode=live}): brings the breakout strategy to the present and then runs it on
 * the AccelPix stream, on one dedicated thread, through {@link LiveSessionCore}. Start-up sequence:
 * <ol>
 *   <li>Open the push stream and wait for it to connect: every trade from now on queues up and none is missed
 *       while warming up. AccelPix allows ONE hub connection per api key, so the history calls below ride
 *       this same socket ({@code AccelpixTickProvider.invoke}) rather than opening a second one.</li>
 *   <li>Warm up from the local market-data store (whatever it holds within {@code historyDays}; read-only —
 *       a separate data app fills it), then from AccelPix 1-min history for everything newer, up to the last
 *       COMPLETE minute. Two months of 1-min bars run through the engine in about a second.</li>
 *   <li>Stitch: fetch AccelPix back-ticks from the first un-fed minute and play them in, then drain the stream
 *       queue; the core drops the overlap by time.</li>
 *   <li>Loop: poll the stream with a short timeout and give the core the wall clock between ticks, so bars
 *       close at their boundary even when no tick arrives (the day's last bar closes at 15:45, not tomorrow).
 *       <b>Gap-fill (slice 3b):</b> whenever the provider reports a new connection (it reconnected after a
 *       drop), the ticks missed in between are fetched with back-ticks from the last fed time and played in
 *       BEFORE the first tick of the new connection, so no bar is left with a hole; the core's time-order
 *       dedup discards the overlap.</li>
 * </ol>
 * Signals go to the shared {@link SignalListener}; closed trades are logged and kept in the core's ledger.
 * A failure during warm-up is fatal for the session (a half-warmed engine would emit wrong levels) and is
 * logged as such; the web app stays up. Nothing is persisted by this app.
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "live")
public class LiveSession implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LiveSession.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long POLL_MS = 250;
    private static final long CONNECT_WAIT_MS = 60_000;
    private static final int WARM_BARS_EXPECTED = 25 * 375;

    private final LiveProperties live;
    private final DataProperties data;
    private final SignalListener signalListener;
    private final LivePublisher publisher;

    private volatile LiveSessionCore core;
    private volatile AccelpixTickProvider provider;
    private volatile boolean running;
    private volatile String state = "STARTING";

    public LiveSession(LiveProperties live, DataProperties data, SignalListener signalListener, LivePublisher publisher) {
        this.live = live;
        this.data = data;
        this.signalListener = signalListener;
        this.publisher = publisher;
    }

    @Override
    public void run(ApplicationArguments args) {
        running = true;
        Thread t = new Thread(this::session, "live-session");
        t.start();
    }

    private void session() {
        String symbol = live.symbols().get(0);
        LiveSessionCore engine = new LiveSessionCore(symbol, live.tf(), live.literal(), live.stopLossAtr(),
                signalListener::onSignal, publisher::accept);
        this.core = engine;
        publisher.attach(this::status);
        log.info("LIVE session starting: {} tf {}m literal {} stopLossAtr {} store {}",
                symbol, live.tf(), live.literal(), live.stopLossAtr(), data.path());
        AccelpixTickProvider stream = new AccelpixTickProvider(live);
        this.provider = stream;
        try {
            if (!stream.awaitConnected(CONNECT_WAIT_MS)) {
                throw new IllegalStateException("AccelPix stream did not connect within " + CONNECT_WAIT_MS + " ms");
            }
            state = "WARMING";
            AccelpixHistoryClient history = new AccelpixHistoryClient(stream, symbol);
            long stitchFrom = warmUp(engine, history, symbol);
            stitch(engine, history, stitchFrom);
            engine.goLive();
            state = "LIVE";
            loop(engine, stream, history);
        } catch (Exception e) {
            state = "FAILED";
            log.error("LIVE session FAILED - strategy is NOT running: {}", e.toString(), e);
        } finally {
            stream.close();
        }
    }

    /** The UI's view of the session; safe to call from any thread (reads volatiles and the core's snapshot). */
    LiveStatus status() {
        LiveSessionCore c = core;
        AccelpixTickProvider p = provider;
        LiveSessionCore.Status s = c == null ? null : c.status();
        boolean feed = p != null && p.isConnected();
        if (s == null) {
            return new LiveStatus(state, feed, "FLAT", 0, null, 0, 0, 0, 0, 0, false, null, null, 0, 0, live.tf());
        }
        return new LiveStatus(state, feed, s.position().name(), s.entryPrice(), LivePublisher.nullIfNaN(s.lastPrice()), s.lastTickMillis(),
                s.warmBars(), s.barsClosed(), s.ticksSeen(), s.ticksDropped(), s.longRegime(),
                LivePublisher.nullIfNaN(s.buyLevel()), LivePublisher.nullIfNaN(s.shortLevel()),
                s.trades(), s.reconstructedTrades(), live.tf());
    }

    /**
     * Feeds the store's bars and then AccelPix's newer bars, complete minutes only; returns the epoch millis
     * from which ticks must be stitched (the end of the last bar fed, or the window start if nothing was).
     */
    long warmUp(LiveSessionCore engine, AccelpixHistoryClient history, String symbol) throws IOException {
        long now = System.currentTimeMillis();
        LocalDate today = LocalDate.now(IST);
        long windowStart = today.minusDays(data.historyDays()).atStartOfDay(IST).toInstant().toEpochMilli();
        long fedUntil = windowStart;
        int fromStore = 0;
        if (Files.exists(Path.of(data.path()))) {
            try (DbTickProvider db = new DbTickProvider(data.path(), data.symbol(), windowStart)) {
                Bar bar;
                while ((bar = db.next()) != null) {
                    if (isComplete(bar, now)) {
                        engine.warmUp(bar);
                        fedUntil = Math.max(fedUntil, bar.windowEnd());
                        fromStore++;
                    }
                }
            }
        }
        log.info("LIVE warm-up: {} bars from store {} (until {})", fromStore, data.path(), ist(fedUntil));
        LocalDate tailFrom = Instant.ofEpochMilli(fedUntil).atZone(IST).toLocalDate();
        List<Bar> tail = history.intradayBars(tailFrom, today, 1);
        int fromHistory = 0;
        for (Bar bar : tail) {
            if (bar.windowStart() >= fedUntil && isComplete(bar, now)) {
                engine.warmUp(bar);
                fedUntil = Math.max(fedUntil, bar.windowEnd());
                fromHistory++;
            }
        }
        log.info("LIVE warm-up: {} bars from AccelPix history {}..{} (until {})", fromHistory, tailFrom, today, ist(fedUntil));
        int total = engine.status().warmBars();
        if (total < WARM_BARS_EXPECTED) {
            log.warn("LIVE warm-up has only {} 1-min bars (< {}): the regime may not be valid yet", total, WARM_BARS_EXPECTED);
        }
        return fedUntil;
    }

    /** Plays the back-ticks from {@code fromMillis} into the core so the first streamed tick continues seamlessly. */
    void stitch(LiveSessionCore engine, AccelpixHistoryClient history, long fromMillis) throws IOException {
        long todayStart = LocalDate.now(IST).atStartOfDay(IST).toInstant().toEpochMilli();
        long from = Math.max(fromMillis, todayStart);
        LocalDateTime cutoff = Instant.ofEpochMilli(from).atZone(IST).toLocalDateTime();
        List<Tick> ticks = history.backTicks(cutoff);
        for (Tick tick : ticks) {
            engine.onTick(tick);
        }
        log.info("LIVE stitch: {} back-ticks from {} IST played in; status {}", ticks.size(), cutoff, engine.status());
    }

    private void loop(LiveSessionCore engine, AccelpixTickProvider stream, AccelpixHistoryClient history) {
        log.info("LIVE streaming {} - runs until stopped", live.symbols());
        int seenConnections = stream.connections();
        while (running) {
            seenConnections = step(engine, stream, history, seenConnections);
        }
    }

    /**
     * One loop iteration: poll a tick; if the stream has reconnected since the last iteration, set aside
     * everything already queued, gap-fill from the core's last fed time, then feed the set-aside ticks (the
     * core drops the ones the back-ticks already covered and keeps the newer ones); then the clock. Returns
     * the connection count now accounted for. A failed gap-fill is logged and retried next iteration.
     */
    int step(LiveSessionCore engine, AccelpixTickProvider stream, AccelpixHistoryClient history, int seenConnections) {
        Tick tick = stream.poll(POLL_MS);
        int connections = stream.connections();
        if (connections != seenConnections) {
            List<Tick> queued = new java.util.ArrayList<>();
            if (tick != null) {
                queued.add(tick);
            }
            for (Tick more = stream.poll(0); more != null; more = stream.poll(0)) {
                queued.add(more);
            }
            try {
                log.warn("LIVE stream reconnected (connection #{}) - gap-filling from {}", connections, ist(engine.lastFedMillis()));
                stitch(engine, history, engine.lastFedMillis());
                seenConnections = connections;
            } catch (IOException e) {
                log.warn("LIVE gap-fill failed, will retry: {}", e.getMessage());
            }
            for (Tick t : queued) {
                engine.onTick(t);
            }
            engine.onClock(System.currentTimeMillis());
            return seenConnections;
        }
        if (tick != null) {
            engine.onTick(tick);
        }
        engine.onClock(System.currentTimeMillis());
        return seenConnections;
    }

    /** A 1-min bar is complete once its window has ended; the current minute is left to the tick stitch. */
    static boolean isComplete(Bar bar, long nowMillis) {
        return bar.windowEnd() <= nowMillis;
    }

    @PreDestroy
    void shutdown() {
        running = false;
    }

    /** The stream once the session has opened it, else null. Exposed for the liveness monitor. */
    public AccelpixTickProvider provider() {
        return provider;
    }

    /** Wall-clock millis of the last tick the strategy finished processing; 0 if none yet. */
    public long lastProcessedMillis() {
        LiveSessionCore c = core;
        return c == null ? 0 : c.lastProcessedMillis();
    }

    /** The running core (status, ledger, forming bar) for the live UI; null until the session thread starts. */
    public LiveSessionCore core() {
        return core;
    }

    private static String ist(long millis) {
        return Instant.ofEpochMilli(millis).atZone(IST).toLocalDateTime().toString();
    }
}
