package com.nqpulse.dataprovider.live;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live source of ticks (SEAM 1, live side): AccelPix PUSHES every trade to this app over its streaming hub,
 * replacing the earlier 250ms REST poll of {@code /quote}. The hub is ASP.NET Core SignalR (JSON protocol
 * over a WebSocket) at {@code wss://host/api/fda/apidata/stream?api_token=KEY} — the exact transport the
 * vendor's own {@code pix-apidata} Python SDK uses. Each pushed trade is enqueued as a {@link Tick};
 * {@link #next()} blocks until one is available, so the consumer side is unchanged from the poller.
 *
 * <p><b>Wire sequence</b> (all records end with the SignalR separator {@code 0x1E}):
 * <ol>
 *   <li>{@code POST .../stream/negotiate?negotiateVersion=1&api_token=KEY} → {@code connectionToken}.</li>
 *   <li>Open the WebSocket at {@code .../stream?api_token=KEY&id=TOKEN}; send the handshake
 *       {@code {"protocol":"json","version":1}}; the server answers {@code {}} (or {@code {"error":..}}).</li>
 *   <li>Invoke hub method {@code Ticks} with the symbol list (= the SDK's {@code subscribeTrade}).</li>
 *   <li>Trades arrive as invocations with target {@code t}: {@code {ticker, price, qty, volume, oi, time}}
 *       where {@code time} is seconds since 1980-01-01 00:00 IST (the SDK's epoch) and {@code qty} is the
 *       quantity of THAT trade — the per-tick increment the bar pipeline wants, so no cumulative→incremental
 *       volume normaliser is needed. The {@code _t} subscribe-time snapshot is deliberately ignored: it can be
 *       a stale last trade (pre-market = yesterday's close) that would open a bar in the wrong bucket.</li>
 *   <li>Client pings every {@code PING_INTERVAL_MS} (SignalR expects a client keep-alive); server pings
 *       (type 6) and completions (type 3) are consumed silently.</li>
 * </ol>
 * On any close or failure the connector thread re-negotiates with bounded backoff and re-subscribes, for as
 * long as the provider is open.
 *
 * <p><b>One connection per api key.</b> AccelPix closes an existing hub connection (server close, type 7)
 * the moment a second one is opened with the same key — observed 2026-10-25 when a separate history
 * connection bounced the stream. So the history calls ({@code IEod}, {@code TicksHistory}) are sent over THIS
 * socket as ordinary request/response invocations ({@link #invoke}): completions (type 3) are matched to the
 * pending future by {@code invocationId}, exactly as the vendor's SDK does on its single connection. The connection stays up outside market hours (server keep-alives), so
 * {@link #lastServerMessageMillis()} is the liveness heartbeat for the transport and
 * {@link #lastTickMillis()} for the data.
 *
 * <p><b>One parse per record.</b> Each incoming record is parsed into a JSON tree exactly once (Jackson 3,
 * the JSON library Spring Boot 4 ships) and dispatched on its {@code type}; the earlier version re-parsed the
 * same text up to three times (ticks, then type, then completion). The static {@code String} helpers that
 * remain exist for the unit tests and delegate to the tree-based ones.
 *
 * <p>The trust-all SSL context carried over from nqTicker is kept: AccelPix's certificate is not in the
 * default JDK trust store. All protocol parsing is in static, side-effect-free helpers so it is unit-tested
 * without a network; the connect/subscribe/reconnect behaviour is tested against a fake hub.
 */
public class AccelpixTickProvider implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AccelpixTickProvider.class);

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    static final String HUB_PATH = "/api/fda/apidata/stream";
    static final char RECORD_SEPARATOR = '\u001e';
    static final String HANDSHAKE = "{\"protocol\":\"json\",\"version\":1}" + RECORD_SEPARATOR;
    static final String PING = "{\"type\":6}" + RECORD_SEPARATOR;
    static final String SUBSCRIBE_METHOD = "Ticks";
    static final String TRADE_TARGET = "t";

    static final int TYPE_INVOCATION = 1;
    static final int TYPE_COMPLETION = 3;
    static final int TYPE_PING = 6;
    static final int TYPE_CLOSE = 7;

    private static final long EPOCH_1980_IST_MILLIS =
            ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, IST).toInstant().toEpochMilli();
    private static final long PING_INTERVAL_MS = 15_000;
    private static final long[] RECONNECT_BACKOFF_MS = {1_000, 2_000, 5_000, 10_000, 30_000};

    private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) { }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };

    private final OkHttpClient http;
    private final String negotiateUrl;
    private final String socketUrl;
    private final List<String> symbols;
    private final BlockingQueue<Tick> ticks = new LinkedBlockingQueue<>();
    private final AtomicInteger invocationIds = new AtomicInteger();
    private final ScheduledExecutorService pinger;
    private final Thread connector;

    private final ConcurrentHashMap<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();

    private volatile boolean running;
    private volatile boolean connected;
    private volatile int connections;
    private volatile WebSocket socket;
    private volatile long lastServerMessageMillis;
    private volatile long lastTickMillis;

    /**
     * Builds the trust-all HTTP client and the hub URLs (api token URL-encoded into the query string), then
     * starts the connector thread, which negotiates, opens the stream, subscribes, and reconnects on loss.
     */
    public AccelpixTickProvider(LiveProperties props) {
        this.http = hubHttpClient(props.httpTimeoutMs());
        String encodedKey = URLEncoder.encode(props.apiKey(), StandardCharsets.UTF_8);
        String hub = props.baseUrl() + HUB_PATH;
        this.negotiateUrl = hub + "/negotiate?negotiateVersion=1&api_token=" + encodedKey;
        this.socketUrl = hub + "?api_token=" + encodedKey;
        this.symbols = List.copyOf(props.symbols());
        this.pinger = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "accelpix-ping");
            t.setDaemon(true);
            return t;
        });
        this.running = true;
        this.pinger.scheduleAtFixedRate(this::ping, PING_INTERVAL_MS, PING_INTERVAL_MS, TimeUnit.MILLISECONDS);
        this.connector = new Thread(this::connectLoop, "accelpix-stream");
        this.connector.setDaemon(true);
        this.connector.start();
    }

    /** Blocks until the next pushed tick arrives; returns {@code null} if the caller's thread is interrupted. */
    public Tick next() {
        try {
            return ticks.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Waits up to {@code timeoutMs} for the next pushed tick; {@code null} on timeout or interrupt. Lets a
     * single-threaded consumer interleave clock-driven work (bar closes) with tick handling.
     */
    public Tick poll(long timeoutMs) {
        try {
            return ticks.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** True while a handshaken socket is up (subscribed and able to carry invocations). */
    public boolean isConnected() {
        return connected;
    }

    /**
     * How many connections have completed the handshake so far: 1 after the first connect, +1 per reconnect.
     * A consumer that sees it grow knows ticks may have been missed and can gap-fill before continuing.
     */
    public int connections() {
        return connections;
    }

    /** Waits up to {@code timeoutMs} for the stream to be connected; returns whether it is. */
    public boolean awaitConnected(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!connected && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return connected;
            }
        }
        return connected;
    }

    /**
     * Sends a hub invocation on the live socket and returns its completion's {@code result} (a JSON array
     * for the history methods). Fails immediately if the stream is not connected, fails with the hub's error
     * text when the server rejects the call, and fails if the socket closes before the reply arrives.
     */
    public CompletableFuture<JsonNode> invoke(String method, Object... arguments) {
        CompletableFuture<JsonNode> reply = new CompletableFuture<>();
        WebSocket ws = socket;
        if (ws == null || !connected) {
            reply.completeExceptionally(new IOException("AccelPix stream not connected"));
            return reply;
        }
        String id = String.valueOf(invocationIds.incrementAndGet());
        pending.put(id, reply);
        if (!ws.send(invocation(id, method, arguments))) {
            pending.remove(id);
            reply.completeExceptionally(new IOException("AccelPix socket refused the invocation"));
        }
        return reply;
    }

    /** Routes a completion to the invocation waiting for it; completions nobody awaits (subscribe) are dropped. */
    private void settle(JsonNode completion) {
        CompletableFuture<JsonNode> reply = pending.remove(completion.path("invocationId").asString(""));
        if (reply == null) {
            return;
        }
        if (completion.hasNonNull("error")) {
            reply.completeExceptionally(new IOException(completion.get("error").asString("")));
        } else {
            reply.complete(resultOf(completion));
        }
    }

    private void failPending(String why) {
        for (String id : List.copyOf(pending.keySet())) {
            CompletableFuture<JsonNode> reply = pending.remove(id);
            if (reply != null) {
                reply.completeExceptionally(new IOException(why));
            }
        }
    }

    /** A completion's {@code result}, unwrapping a JSON-in-a-string payload; an absent result is an empty array. */
    static JsonNode resultOf(JsonNode completion) {
        JsonNode result = completion.path("result");
        if (result.isString()) {
            JsonNode unwrapped = tree(result.asString(""));
            if (unwrapped != null) {
                return unwrapped;
            }
            log.warn("AccelPix completion result is not JSON: {}", result.asString(""));
        }
        return result.isMissingNode() ? MAPPER.createArrayNode() : result;
    }

    @Override
    public void close() {
        running = false;
        WebSocket open = socket;
        if (open != null) {
            open.close(1000, "shutdown");
        }
        connector.interrupt();
        pinger.shutdownNow();
        http.dispatcher().executorService().shutdown();
        http.connectionPool().evictAll();
    }

    /** Wall-clock millis of the last message of any kind from the hub (ticks, pings, completions); 0 if none yet. */
    public long lastServerMessageMillis() {
        return lastServerMessageMillis;
    }

    /** Wall-clock millis of the last pushed trade; 0 if none yet. Proves data is flowing. */
    public long lastTickMillis() {
        return lastTickMillis;
    }

    /**
     * Connector lifecycle: negotiate, open the socket, then park until that socket closes or fails; back off
     * (bounded, reset after a connection that completed its handshake) and repeat while open. Every failure
     * is logged and retried, never fatal, so a dropped feed recovers without a restart.
     */
    private void connectLoop() {
        int failures = 0;
        while (running) {
            HubListener listener = new HubListener();
            try {
                String token = negotiate();
                socket = http.newWebSocket(new Request.Builder().url(socketUrl + "&id=" + token).build(), listener);
                listener.closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("AccelPix connect failed: {}", e.getMessage());
            }
            socket = null;
            if (!running) {
                return;
            }
            failures = listener.established ? 0 : failures + 1;
            long backoff = RECONNECT_BACKOFF_MS[Math.min(failures, RECONNECT_BACKOFF_MS.length - 1)];
            log.info("AccelPix stream down - reconnecting in {} ms", backoff);
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private String negotiate() throws IOException {
        return negotiate(http, negotiateUrl);
    }

    /**
     * SignalR negotiate: POST with an empty body; returns the connection token the socket URL must carry.
     * Shared with {@link AccelpixHistoryClient}, which opens its own short-lived hub connections.
     */
    static String negotiate(OkHttpClient http, String negotiateUrl) throws IOException {
        Request request = new Request.Builder()
                .url(negotiateUrl)
                .post(RequestBody.create(new byte[0], null))
                .build();
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("negotiate HTTP " + response.code());
            }
            return connectionToken(response.body().string());
        }
    }

    /**
     * The OkHttp client every AccelPix hub connection uses: bounded connect, unbounded read (the socket is
     * long-lived), and the trust-all SSL context AccelPix's certificate requires.
     */
    static OkHttpClient hubHttpClient(long connectTimeoutMs) {
        return new OkHttpClient.Builder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .sslSocketFactory(trustAllSslContext().getSocketFactory(), TRUST_ALL)
                .hostnameVerifier((host, session) -> true)
                .build();
    }

    private void ping() {
        WebSocket open = socket;
        if (open != null) {
            open.send(PING);
        }
    }

    /**
     * Per-connection socket callbacks (OkHttp invokes them on its reader thread, one at a time). The first
     * record is the handshake reply; once it is clean the subscription is sent, and from then on each record
     * is parsed once and dispatched by type: trade invocations are enqueued, completions settle their
     * invocation, everything else is housekeeping.
     */
    private final class HubListener extends WebSocketListener {

        final CountDownLatch closed = new CountDownLatch(1);
        volatile boolean established;
        private boolean handshakeDone;

        @Override
        public void onOpen(WebSocket ws, Response response) {
            log.info("AccelPix stream connected - sending handshake");
            ws.send(HANDSHAKE);
        }

        @Override
        public void onMessage(WebSocket ws, String text) {
            long now = System.currentTimeMillis();
            lastServerMessageMillis = now;
            for (String record : splitRecords(text)) {
                handle(ws, record, now);
            }
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
        }

        @Override
        public void onClosed(WebSocket ws, int code, String reason) {
            log.warn("AccelPix stream closed: {} {}", code, reason);
            connected = false;
            failPending("AccelPix stream closed before replying: " + code + " " + reason);
            closed.countDown();
        }

        @Override
        public void onFailure(WebSocket ws, Throwable t, Response response) {
            log.warn("AccelPix stream failure: {}", t.toString());
            connected = false;
            failPending("AccelPix stream failed before replying: " + t);
            closed.countDown();
        }

        private void handle(WebSocket ws, String record, long now) {
            JsonNode node = tree(record);
            if (!handshakeDone) {
                String error = handshakeError(node, record);
                if (error != null) {
                    log.error("AccelPix handshake rejected: {}", error);
                    ws.close(1000, "handshake rejected");
                    return;
                }
                handshakeDone = true;
                established = true;
                ws.send(invocation(String.valueOf(invocationIds.incrementAndGet()), SUBSCRIBE_METHOD, symbols));
                connections++;
                connected = true;
                log.info("AccelPix handshake ok - subscribed {} to {}", SUBSCRIBE_METHOD, symbols);
                return;
            }
            if (node == null) {
                log.debug("AccelPix ignored unparseable message: {}", record);
                return;
            }
            int type = messageType(node);
            if (type == TYPE_INVOCATION) {
                List<Tick> trades = parseTicks(node, now);
                if (!trades.isEmpty()) {
                    lastTickMillis = now;
                    ticks.addAll(trades);
                } else {
                    log.debug("AccelPix ignored invocation: {}", record);
                }
            } else if (type == TYPE_COMPLETION) {
                settle(node);
            } else if (type == TYPE_CLOSE) {
                log.warn("AccelPix server requested close: {}", record);
            } else if (type != TYPE_PING) {
                log.debug("AccelPix ignored message: {}", record);
            }
        }
    }

    /** Parses one record into a JSON tree, or {@code null} if it is not JSON. */
    static JsonNode tree(String record) {
        try {
            return MAPPER.readTree(record);
        } catch (JacksonException e) {
            return null;
        }
    }

    /** Splits one WebSocket text frame into SignalR records (a frame may carry several), dropping empties. */
    static List<String> splitRecords(String frame) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < frame.length(); i++) {
            if (frame.charAt(i) == RECORD_SEPARATOR) {
                if (i > start) {
                    out.add(frame.substring(start, i));
                }
                start = i + 1;
            }
        }
        if (start < frame.length()) {
            out.add(frame.substring(start));
        }
        return out;
    }

    /** The negotiate reply's {@code connectionToken} (negotiateVersion 1), else its {@code connectionId}. */
    static String connectionToken(String negotiateJson) throws IOException {
        JsonNode node = tree(negotiateJson);
        if (node == null) {
            throw new IOException("negotiate reply is not JSON: " + negotiateJson);
        }
        JsonNode token = node.hasNonNull("connectionToken") ? node.get("connectionToken") : node.get("connectionId");
        if (token == null) {
            throw new IOException("negotiate reply has no connection token: " + negotiateJson);
        }
        return token.asString("");
    }

    /** The handshake reply's error text, or {@code null} when the server accepted ({@code {}}). */
    static String handshakeError(String record) {
        return handshakeError(tree(record), record);
    }

    private static String handshakeError(JsonNode node, String record) {
        if (node == null) {
            return "malformed handshake reply: " + record;
        }
        return node.hasNonNull("error") ? node.get("error").asString("") : null;
    }

    /** The SignalR message {@code type} of a record, or -1 if absent/unparseable. */
    static int messageType(String record) {
        JsonNode node = tree(record);
        return node == null ? -1 : messageType(node);
    }

    private static int messageType(JsonNode node) {
        return node.path("type").asInt(-1);
    }

    /** String form of {@link #parseTicks(JsonNode, long)}: an unparseable record yields an empty list. */
    static List<Tick> parseTicks(String record, long receivedAtMillis) {
        JsonNode node = tree(record);
        return node == null ? List.of() : parseTicks(node, receivedAtMillis);
    }

    /**
     * Maps a trade invocation (type 1, target {@code t}) to ticks — one per argument object; any other
     * record yields an empty list. Tick time = the exchange time ({@code time} seconds since 1980-01-01 IST,
     * falling back to the receive time if absent); tick volume = {@code qty}, the increment of this trade.
     * The quote-snapshot fields (ohlc/bid/ask) are not on the trade stream and are left 0, like the CSV source.
     */
    static List<Tick> parseTicks(JsonNode node, long receivedAtMillis) {
        if (messageType(node) != TYPE_INVOCATION || !TRADE_TARGET.equals(node.path("target").asString(""))) {
            return List.of();
        }
        List<Tick> out = new ArrayList<>();
        for (JsonNode trade : node.path("arguments")) {
            if (!trade.isObject()) {
                continue;
            }
            long seconds = trade.path("time").asLong(0);
            long timeMillis = seconds > 0 ? toEpochMillis(seconds) : receivedAtMillis;
            out.add(new Tick(
                    trade.path("ticker").asString(""),
                    trade.path("price").asDouble(0.0),
                    0, 0, 0, 0, 0, 0,
                    trade.path("qty").asLong(0),
                    trade.path("oi").asLong(0),
                    timeMillis));
        }
        return out;
    }

    /** Converts AccelPix's trade clock (seconds since 1980-01-01 00:00 IST) to Unix epoch millis. */
    static long toEpochMillis(long secondsSince1980Ist) {
        return EPOCH_1980_IST_MILLIS + secondsSince1980Ist * 1000L;
    }

    /** Encodes a SignalR client invocation record ({@code type 1}) with the given id, hub method and arguments. */
    static String invocation(String invocationId, String target, Object... arguments) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", TYPE_INVOCATION);
        message.put("invocationId", invocationId);
        message.put("target", target);
        message.put("arguments", arguments);
        return MAPPER.writeValueAsString(message) + RECORD_SEPARATOR;
    }

    private static SSLContext trustAllSslContext() {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{TRUST_ALL}, null);
            return ctx;
        } catch (Exception e) {
            throw new RuntimeException("Failed to create trust-all SSL context", e);
        }
    }
}
