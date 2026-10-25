package com.nqpulse.strategy.backtest;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.backtest.BacktestProperties;
import com.nqpulse.dataprovider.backtest.CsvTickProvider;
import com.nqpulse.dataprovider.backtest.DbTickProvider;
import com.nqpulse.dataprovider.live.Tick;
import com.nqpulse.execution.Signal;
import com.nqpulse.execution.SignalListener;
import com.nqpulse.strategy.backtest.swingmaster.OhlcCandle;
import com.nqpulse.strategy.backtest.swingmaster.SignalType;
import com.nqpulse.strategy.backtest.swingmaster.SwingSignalEngine;
import com.nqpulse.strategy.breakout.BarIndicators;
import com.nqpulse.strategy.breakout.BreakoutEngine;
import com.nqpulse.strategy.breakout.TickBarAdapter;
import com.nqpulse.validation.AmiBarLogReader;
import com.nqpulse.web.CandleUpdate;
import com.nqpulse.web.ChartUpdate;
import com.nqpulse.web.IndicatorBar;
import com.nqpulse.web.IndicatorUpdate;
import com.nqpulse.web.TimeframeAggregator;

/**
 * UI-driven backtest replay (active in backtest mode), split into two decoupled halves so the engine is
 * never slowed by the screen:
 *
 * <ul>
 *   <li><b>Engine (producer)</b> — a worker thread that pulls every bar, runs the strategy, and writes the
 *       result into a buffer. No sleep, no WebSocket: it runs at full CPU speed, finishes in seconds, and
 *       computes every signal. This is the "backend has no delay in calc."</li>
 *   <li><b>Publisher (consumer)</b> — a scheduled tick that reveals buffered candles to the chart at the UI
 *       playback speed ({@code delayMs}), aggregated server-side into the selected timeframe. It trails the
 *       engine and never blocks it; if the browser lags, it just falls behind. {@code delayMs == 0} jumps to
 *       the end and shows the complete series.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "mode", havingValue = "backtest", matchIfMissing = true)
public class BacktestReplay {

    private static final Logger log = LoggerFactory.getLogger(BacktestReplay.class);

    private static final String CANDLES_TOPIC = "/topic/candles";
    private static final String INDICATORS_TOPIC = "/topic/indicators";
    private static final String STATUS_TOPIC = "/topic/replay/status";
    private static final long MAX_DELAY_MS = 2_000;
    private static final long MAX_BARS_LIMIT = 2_000_000;
    private static final long PUBLISH_INTERVAL_MS = 50;
    // Hard cap on candles revealed per 50ms tick, so the animation can never flood the browser no matter
    // how fast the slider is set. 2/tick = ~40 candles/sec max; for "show me everything" use delayMs=0.
    private static final int MAX_REVEAL_PER_TICK = 2;
    private static final int FLUSH_CAP = 100;
    private static final int SERIES_CAP = 30_000;

    public enum State { IDLE, RUNNING, PAUSED }

    private final BacktestProperties props;
    private final SignalListener signalListener;
    private final SimpMessagingTemplate messaging;
    private final SwingSignalEngine signalEngine = new SwingSignalEngine();

    // Engine (producer) — single writer.
    private volatile CandleUpdate[] buffer;
    private volatile long produced;
    private volatile boolean computeDone;
    private volatile Thread engine;
    private volatile long maxBars = 1_500;

    // Shared controls.
    private volatile State state = State.IDLE;
    private volatile long delayMs = 50;
    private volatile int tf = 1;

    // Publisher (consumer) — guarded by pubLock.
    private final Object pubLock = new Object();
    private volatile long published;
    private double revealBudget;
    private boolean finalized;
    private final LinkedHashMap<Long, CandleUpdate> pendingBuckets = new LinkedHashMap<>();
    private boolean haveBucket;
    private long bucketTime;
    private double bucketOpen, bucketHigh, bucketLow, bucketClose;
    private String bucketSignal;

    public BacktestReplay(BacktestProperties props, SignalListener signalListener,
                          SimpMessagingTemplate messaging) {
        this.props = props;
        this.signalListener = signalListener;
        this.messaging = messaging;
    }

    /** Stops any running replay and starts a fresh one: engine begins computing immediately, full speed. */
    public synchronized ReplayStatus start(long requestedDelayMs, long requestedMaxBars, int requestedTf) {
        stop();
        this.delayMs = clampDelay(requestedDelayMs);
        this.maxBars = clampMaxBars(requestedMaxBars);
        this.tf = clampTf(requestedTf);
        signalEngine.reset();
        buffer = new CandleUpdate[(int) maxBars];
        produced = 0;
        published = 0;
        computeDone = false;
        finalized = false;
        synchronized (pubLock) {
            pendingBuckets.clear();
            haveBucket = false;
            revealBudget = 0;
        }
        messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(true, List.of()));
        messaging.convertAndSend(INDICATORS_TOPIC, new IndicatorUpdate(true, List.of()));
        state = State.RUNNING;
        engine = new Thread(this::compute, "backtest-engine");
        engine.setDaemon(true);
        engine.start();
        log.info("Backtest started: up to {} bars, tf={}m, playback {}ms/bar", maxBars, tf, delayMs);
        return broadcastStatus();
    }

    public ReplayStatus pause() {
        if (state == State.RUNNING) {
            state = State.PAUSED;
        }
        return broadcastStatus();
    }

    public ReplayStatus resume() {
        if (state == State.PAUSED) {
            state = State.RUNNING;
        }
        return broadcastStatus();
    }

    public synchronized ReplayStatus stop() {
        state = State.IDLE;
        if (engine != null) {
            engine.interrupt();
            engine = null;
        }
        return status();
    }

    public ReplayStatus setSpeed(long requestedDelayMs) {
        this.delayMs = clampDelay(requestedDelayMs);
        return status();
    }

    /**
     * Changes the operating timeframe. Because {@code tf} is now the strategy's periodicity (not a
     * display-only zoom), changing it re-runs the backtest from the start on the new bar size — exactly
     * what AmiBroker does when you switch chart periodicity. A no-op if the timeframe is unchanged; when
     * idle it just records the choice for the next {@link #start}.
     */
    public synchronized ReplayStatus setTimeframe(int requestedTf) {
        int newTf = clampTf(requestedTf);
        if (newTf == tf) {
            return status();
        }
        if (state == State.IDLE) {
            tf = newTf;
            return broadcastStatus();
        }
        return start(delayMs, maxBars, newTf);
    }

    public ReplayStatus status() {
        return new ReplayStatus(state, published, produced, delayMs, tf);
    }

    /**
     * Engine thread: roll the 1-min DB stream into operating-timeframe bars ({@code tf}), run each completed
     * operating bar through the strategy as fast as possible into the buffer, then mark done. Feeding the
     * engine tf-min bars (instead of every 1-min bar) is what makes the timeframe a real operating periodicity:
     * the strategy decides on tf-min bars, so signals fire ~tf-times less often.
     */
    private void compute() {
        if ("barlog".equalsIgnoreCase(props.source())) {
            computeFromBarLog();
        } else if ("ticks".equalsIgnoreCase(props.source())) {
            computeFromTicks();
        } else {
            computeFromCandles();
        }
    }

    private void computeFromCandles() {
        OperatingBarAggregator aggregator = new OperatingBarAggregator(tf);
        try (DbTickProvider provider = new DbTickProvider(props.dbPath(), props.symbol())) {
            Bar oneMin;
            while (state != State.IDLE && produced < maxBars && (oneMin = provider.next()) != null) {
                Bar completed = aggregator.accept(oneMin);
                if (completed != null) {
                    buffer[(int) produced] = processBar(completed);
                    produced++;
                }
            }
            if (state != State.IDLE && produced < maxBars) {
                Bar last = aggregator.flush();
                if (last != null) {
                    buffer[(int) produced] = processBar(last);
                    produced++;
                }
            }
        } catch (RuntimeException e) {
            log.warn("Backtest compute aborted: {}", e.getMessage());
        }
        computeDone = true;
        log.info("Backtest compute finished: {} bars", produced);
    }

    /**
     * Demo path ({@code nqpulse.backtest.source=ticks}): replay real historical ticks from the tick CSV and
     * stream the <b>forming</b> bar tick-by-tick to the chart, the way a live feed moves — each tick updates
     * the current candle's high/low/close (same bucket time) until the bucket rolls and a new candle begins,
     * rather than printing each bar already complete. {@code delayMs} paces it: {@code 0} replays fast and
     * coarse (many ticks folded per update), larger values are slower and finer (watch it grow). There is no
     * strategy engine here yet — the breakout Layer-1 engine will consume the same completed bars — so the
     * candles carry no signals; this shows the live-style data path. Runs on its own thread and does its own
     * pacing/streaming, so the candle-mode {@link #publishTick} scheduler is skipped in this mode.
     */
    private void computeFromTicks() {
        TickBarAdapter adapter = new TickBarAdapter(tf);
        BreakoutEngine engine = new BreakoutEngine();
        List<CandleUpdate> closed = new ArrayList<>();
        List<IndicatorBar> indicators = new ArrayList<>();
        try (CsvTickProvider provider = new CsvTickProvider(props.tickCsvPath(), props.symbol())) {
            Tick tick;
            int sinceSend = 0;
            while (state != State.IDLE && closed.size() < maxBars && (tick = provider.next()) != null) {
                while (state == State.PAUSED) {
                    Thread.sleep(20);
                }
                if (state == State.IDLE) {
                    break;
                }
                Bar completed = adapter.accept(tick);
                CandleUpdate completedCandle = null;
                if (completed != null) {
                    BarIndicators ind = engine.process(completed);
                    completedCandle = candleWithSignal(completed, ind);
                    closed.add(completedCandle);
                    IndicatorBar point = toIndicatorBar(ind);
                    indicators.add(point);
                    messaging.convertAndSend(INDICATORS_TOPIC, new IndicatorUpdate(false, List.of(point)));
                }
                int step = delayMs <= 0 ? 200 : 3;
                if (completed != null || ++sinceSend >= step) {
                    sinceSend = 0;
                    streamForming(adapter.forming(), completedCandle);
                    if (completed != null) {
                        produced = closed.size();
                        published = closed.size();
                        broadcastStatus();
                    }
                    if (delayMs > 0) {
                        Thread.sleep(delayMs);
                    }
                }
            }
            Bar last = adapter.flush();
            if (last != null && closed.size() < maxBars) {
                BarIndicators ind = engine.process(last);
                closed.add(candleWithSignal(last, ind));
                indicators.add(toIndicatorBar(ind));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Tick replay aborted: {}", e.getMessage());
        }
        messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(true, downsample(closed, SERIES_CAP)));
        messaging.convertAndSend(INDICATORS_TOPIC, new IndicatorUpdate(true, strideCap(indicators, SERIES_CAP)));
        produced = closed.size();
        published = closed.size();
        computeDone = true;
        state = State.IDLE;
        broadcastStatus();
        log.info("Tick replay finished: {} bars from {}", closed.size(), props.tickCsvPath());
    }

    /**
     * Full-history strategy replay ({@code source=barlog}): streams AmiBroker's own 15-min bars (the per-bar
     * HHV log, 2019-2024) through the oracle-validated live BreakoutEngine and paces completed candles +
     * VWAP/band overlays + BUY/SELL/SHORT/COVER markers to the chart. {@code delayMs} is the per-bar pace
     * ({@code 0} = fast batched playback). The bars are inherently 15-min — the UI timeframe selector does
     * not re-aggregate this source. Does its own pacing/streaming, so {@link #publishTick} is skipped.
     */
    private void computeFromBarLog() {
        BreakoutEngine breakout = new BreakoutEngine();
        List<CandleUpdate> closed = new ArrayList<>();
        List<IndicatorBar> indicators = new ArrayList<>();
        List<CandleUpdate> candleBatch = new ArrayList<>();
        List<IndicatorBar> indicatorBatch = new ArrayList<>();
        try {
            List<AmiBarLogReader.Row> rows = AmiBarLogReader.read(Path.of(props.barLogPath()));
            int batch = delayMs <= 0 ? 500 : 1;
            for (AmiBarLogReader.Row row : rows) {
                if (state == State.IDLE || closed.size() >= maxBars) {
                    break;
                }
                while (state == State.PAUSED) {
                    Thread.sleep(20);
                }
                if (state == State.IDLE) {
                    break;
                }
                long start = row.timeSec() * 1000L;
                Bar bar = new Bar(props.symbol(), start, start + 900_000L,
                        row.cols().get("open"), row.cols().get("high"),
                        row.cols().get("low"), row.cols().get("close"),
                        (long) (double) row.cols().get("volume"), 0);
                BarIndicators ind = breakout.process(bar);
                CandleUpdate candle = candleWithSignal(bar, ind);
                IndicatorBar point = toIndicatorBar(ind);
                closed.add(candle);
                indicators.add(point);
                candleBatch.add(candle);
                indicatorBatch.add(point);
                if (candleBatch.size() >= batch) {
                    messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(false, new ArrayList<>(candleBatch)));
                    messaging.convertAndSend(INDICATORS_TOPIC, new IndicatorUpdate(false, new ArrayList<>(indicatorBatch)));
                    candleBatch.clear();
                    indicatorBatch.clear();
                    produced = closed.size();
                    published = closed.size();
                    broadcastStatus();
                    if (delayMs > 0) {
                        Thread.sleep(delayMs);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Bar-log replay aborted: {}", e.getMessage());
        }
        messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(true, downsample(closed, SERIES_CAP)));
        messaging.convertAndSend(INDICATORS_TOPIC, new IndicatorUpdate(true, strideCap(indicators, SERIES_CAP)));
        produced = closed.size();
        published = closed.size();
        computeDone = true;
        state = State.IDLE;
        broadcastStatus();
        log.info("Bar-log replay finished: {} bars from {}", closed.size(), props.barLogPath());
    }

    private static IndicatorBar toIndicatorBar(BarIndicators ind) {
        return new IndicatorBar(ind.timeSeconds(), nullIfNaN(ind.vwap()), nullIfNaN(ind.upper()), nullIfNaN(ind.lower()));
    }

    private static Double nullIfNaN(double value) {
        return Double.isNaN(value) ? null : value;
    }

    /** Evenly thins a list to at most {@code cap} entries, always keeping the last, for a bounded reset message. */
    private static <T> List<T> strideCap(List<T> list, int cap) {
        if (list.size() <= cap) {
            return list;
        }
        int stride = (list.size() + cap - 1) / cap;
        List<T> out = new ArrayList<>(cap + 1);
        for (int i = 0; i < list.size(); i += stride) {
            out.add(list.get(i));
        }
        if (out.get(out.size() - 1) != list.get(list.size() - 1)) {
            out.add(list.get(list.size() - 1));
        }
        return out;
    }

    /** Pushes the forming candle (and, when a bucket just rolled, the just-completed labelled bar) so the chart grows it live. */
    private void streamForming(Bar forming, CandleUpdate completedCandle) {
        List<CandleUpdate> batch = new ArrayList<>(2);
        if (completedCandle != null) {
            batch.add(completedCandle);
        }
        if (forming != null) {
            batch.add(toCandleUpdate(forming));
        }
        if (!batch.isEmpty()) {
            messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(false, batch));
        }
    }

    private static CandleUpdate toCandleUpdate(Bar bar) {
        return new CandleUpdate(bar.windowStart() / 1000, bar.open(), bar.high(), bar.low(), bar.close(), null);
    }

    /** A completed candle carrying its strategy signal as the chart marker label (BUY/SHORT/SELL/COVER), or null. */
    private static CandleUpdate candleWithSignal(Bar bar, BarIndicators ind) {
        return new CandleUpdate(bar.windowStart() / 1000, bar.open(), bar.high(), bar.low(), bar.close(), signalLabel(ind));
    }

    /** Picks one marker label per bar, preferring entries (the more meaningful event) over exits. */
    private static String signalLabel(BarIndicators ind) {
        if (ind.buy()) {
            return "BUY";
        }
        if (ind.shortSignal()) {
            return "SHORT";
        }
        if (ind.sell()) {
            return "SELL";
        }
        if (ind.cover()) {
            return "COVER";
        }
        return null;
    }

    /**
     * Publisher tick (every {@code PUBLISH_INTERVAL_MS}): reveal buffered candles at the playback speed and
     * push them to the chart; when playback catches the finished engine, send the complete series and stop.
     */
    @Scheduled(fixedDelay = PUBLISH_INTERVAL_MS)
    void publishTick() {
        if (state != State.RUNNING) {
            return;
        }
        if (props != null && props.source() != null && !"candles".equalsIgnoreCase(props.source())) {
            return;
        }
        synchronized (pubLock) {
            if (delayMs <= 0) {
                published = produced;
            } else {
                revealBudget = Math.min(revealBudget + (double) PUBLISH_INTERVAL_MS / delayMs, MAX_REVEAL_PER_TICK);
                long reveal = Math.min((long) revealBudget, produced - published);
                if (reveal > 0) {
                    revealBudget -= reveal;
                    revealLocked((int) reveal);
                }
            }
            if (computeDone && published >= produced && !finalized) {
                finalized = true;
                broadcastSeriesLocked(computedLocked());
                state = State.IDLE;
                log.info("Backtest playback finished at bar {}", produced);
            }
        }
        broadcastStatus();
    }

    /**
     * Runs one bar through the real Swing Master engine ({@code process} then {@code checkBarSignals}, the
     * afl-bridge order), emits each resulting signal to the {@link SignalListener}, and returns the raw 1-min
     * candle carrying the primary signal label for the chart. Package-private so it can be unit-tested directly.
     */
    CandleUpdate processBar(Bar bar) {
        OhlcCandle candle = toCandle(bar, tf);
        signalEngine.process(candle);
        List<SignalType> signals = signalEngine.checkBarSignals(candle);
        for (SignalType s : signals) {
            signalListener.onSignal(new Signal(bar.windowStart(), bar.symbol(), label(s), bar.close()));
        }
        return new CandleUpdate(
                bar.windowStart() / 1000, bar.open(), bar.high(), bar.low(), bar.close(), primaryLabel(signals));
    }

    private static OhlcCandle toCandle(Bar bar, int tfMinutes) {
        return new OhlcCandle(bar.symbol(),
                Instant.ofEpochMilli(bar.windowStart()), Instant.ofEpochMilli(bar.windowEnd()),
                bar.open(), bar.high(), bar.low(), bar.close(), bar.volume(), bar.tickCount(), tfMinutes);
    }

    private static String label(SignalType type) {
        return switch (type) {
            case LONG_ENTRY -> "BUY";
            case SHORT_ENTRY -> "SHORT";
            case LONG_EXIT -> "SELL";
            case SHORT_EXIT -> "COVER";
            case STOP_LONG, STOP_SHORT -> "STOP";
        };
    }

    /** Picks one label for the chart marker, preferring an entry (the more visually meaningful event). */
    private static String primaryLabel(List<SignalType> signals) {
        if (signals.isEmpty()) {
            return null;
        }
        for (SignalType s : signals) {
            if (s == SignalType.LONG_ENTRY || s == SignalType.SHORT_ENTRY) {
                return label(s);
            }
        }
        return label(signals.get(0));
    }

    private void revealLocked(int count) {
        for (int k = 0; k < count; k++) {
            foldLocked(buffer[(int) (published + k)]);
        }
        published += count;
        if (!pendingBuckets.isEmpty()) {
            List<CandleUpdate> out = downsample(new ArrayList<>(pendingBuckets.values()), FLUSH_CAP);
            pendingBuckets.clear();
            messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(false, out));
        }
    }

    private void foldLocked(CandleUpdate oneMin) {
        long b = TimeframeAggregator.floorToBucket(oneMin.time(), tf * 60L);
        if (!haveBucket || b != bucketTime) {
            haveBucket = true;
            bucketTime = b;
            bucketOpen = oneMin.open();
            bucketHigh = oneMin.high();
            bucketLow = oneMin.low();
            bucketClose = oneMin.close();
            bucketSignal = oneMin.signal();
        } else {
            bucketHigh = Math.max(bucketHigh, oneMin.high());
            bucketLow = Math.min(bucketLow, oneMin.low());
            bucketClose = oneMin.close();
            if (oneMin.signal() != null) {
                bucketSignal = oneMin.signal();
            }
        }
        pendingBuckets.put(bucketTime,
                new CandleUpdate(bucketTime, bucketOpen, bucketHigh, bucketLow, bucketClose, bucketSignal));
    }

    private void broadcastSeriesLocked(List<CandleUpdate> oneMin) {
        pendingBuckets.clear();
        List<CandleUpdate> series = TimeframeAggregator.aggregate(oneMin, tf);
        if (series.isEmpty()) {
            haveBucket = false;
        } else {
            CandleUpdate last = series.get(series.size() - 1);
            haveBucket = true;
            bucketTime = last.time();
            bucketOpen = last.open();
            bucketHigh = last.high();
            bucketLow = last.low();
            bucketClose = last.close();
            bucketSignal = last.signal();
        }
        messaging.convertAndSend(CANDLES_TOPIC, new ChartUpdate(true, downsample(series, SERIES_CAP)));
    }

    private List<CandleUpdate> computedLocked() {
        if (buffer == null || produced == 0) {
            return List.of();
        }
        return Arrays.asList(buffer).subList(0, (int) produced);
    }

    private ReplayStatus broadcastStatus() {
        ReplayStatus status = status();
        messaging.convertAndSend(STATUS_TOPIC, status);
        return status;
    }

    static long clampDelay(long requested) {
        if (requested < 0) {
            return 0;
        }
        return Math.min(requested, MAX_DELAY_MS);
    }

    static long clampMaxBars(long requested) {
        if (requested < 1) {
            return 1;
        }
        return Math.min(requested, MAX_BARS_LIMIT);
    }

    static int clampTf(int requested) {
        return requested == 5 || requested == 15 ? requested : 1;
    }

    /**
     * Caps how many candles one message carries. Over the cap, keep an evenly-spaced subset plus every
     * signal bar and the last bar, so the browser never gets a giant batch.
     */
    static List<CandleUpdate> downsample(List<CandleUpdate> bars, int cap) {
        if (bars.size() <= cap) {
            return new ArrayList<>(bars);
        }
        int stride = (bars.size() + cap - 1) / cap;
        List<CandleUpdate> out = new ArrayList<>(cap + 1);
        for (int i = 0; i < bars.size(); i++) {
            CandleUpdate c = bars.get(i);
            if (i % stride == 0 || c.signal() != null || i == bars.size() - 1) {
                out.add(c);
            }
        }
        return out;
    }

    public record ReplayStatus(State state, long played, long computed, long delayMs, int tf) {
    }
}
