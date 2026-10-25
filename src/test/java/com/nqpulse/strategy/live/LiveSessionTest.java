package com.nqpulse.strategy.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.nqpulse.dataprovider.backtest.Bar;
import com.nqpulse.dataprovider.live.AccelpixHistoryClient;
import com.nqpulse.dataprovider.live.AccelpixTickProvider;
import com.nqpulse.dataprovider.live.LiveProperties;
import com.nqpulse.dataprovider.store.DataProperties;
import com.nqpulse.execution.SignalListener;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveSessionTest {

    private static final char RS = '\u001e';
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long EPOCH_1980 = ZonedDateTime.of(1980, 1, 1, 0, 0, 0, 0, IST).toInstant().toEpochMilli();

    @TempDir
    Path tempDir;

    @Test
    void aMinuteIsCompleteOnlyOnceItsWindowHasEnded() {
        Bar bar = new Bar("NIFTY-1", 600_000, 660_000, 1, 1, 1, 1, 1, 0);

        assertFalse(LiveSession.isComplete(bar, 659_999), "still forming");
        assertTrue(LiveSession.isComplete(bar, 660_000));
        assertTrue(LiveSession.isComplete(bar, 700_000));
    }

    /**
     * Slice 3b: the hub pushes tick A then drops the socket; after the provider reconnects, the loop must fetch
     * the ticks missed meanwhile (B, C via TicksHistory on the new socket) and feed them BEFORE the new
     * connection's first tick D — so the forming bar carries all four prices in time order with nothing dropped.
     */
    @Test
    void reconnectGapFillsFromTheLastFedTickBeforeNewTicksAreProcessed() throws Exception {
        long base = (System.currentTimeMillis() / 900_000L) * 900_000L;
        try (MockWebServer server = new MockWebServer()) {
            FlakyHub hub = new FlakyHub(base);
            server.enqueue(negotiateReply("first"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(hub));
            server.enqueue(negotiateReply("second"));
            server.enqueue(new MockResponse().withWebSocketUpgrade(hub));
            server.start();

            LiveProperties props = props(server);
            LiveSession session = new LiveSession(props, new DataProperties(tempDir.resolve("none.db").toString(), "NIFTY-1", 365),
                    new SignalListener(), new LivePublisher((topic, payload) -> { }));
            LiveSessionCore core = new LiveSessionCore("NIFTY-1", 15, false, 1.0, s -> { });
            try (AccelpixTickProvider stream = new AccelpixTickProvider(props)) {
                assertTrue(stream.awaitConnected(5_000));
                AccelpixHistoryClient history = new AccelpixHistoryClient(stream, "NIFTY-1");
                int seen = stream.connections();
                long deadline = System.currentTimeMillis() + 15_000;
                while (core.status().ticksSeen() < 4 && System.currentTimeMillis() < deadline) {
                    seen = session.step(core, stream, history, seen);
                }

                assertEquals(2, stream.connections(), "the provider reconnected once");
                assertEquals(4, core.status().ticksSeen(), "A, then gap-filled B and C, then D");
                assertEquals(0, core.status().ticksDropped());
                assertEquals(22001, core.forming().open(), "A");
                assertEquals(22004, core.forming().close(), "D last");
                assertEquals(22004, core.forming().high(), "D is the high; A, B, C, D all folded into one bar");
                assertEquals(22001, core.forming().low(), "A");
                assertEquals(1, hub.historyCalls.get(), "exactly one gap-fill");
                assertEquals(base + 90_000, core.lastFedMillis(), "D is the newest fed tick");
            }
        }
    }

    private static LiveProperties props(MockWebServer server) {
        String base = server.url("/").toString();
        return new LiveProperties(base.substring(0, base.length() - 1), "k", List.of("NIFTY-1"), 2000, 15, false, 1.0);
    }

    private static MockResponse negotiateReply(String token) {
        return new MockResponse().setBody(
                "{\"connectionId\":\"cid\",\"connectionToken\":\"" + token + "\",\"negotiateVersion\":1,\"availableTransports\":[]}");
    }

    private static String trade(long millis, double price) {
        return "{\"type\":1,\"target\":\"t\",\"arguments\":[{\"ticker\":\"NIFTY-1\",\"time\":" + (millis - EPOCH_1980) / 1000
                + ",\"price\":" + price + ",\"qty\":10,\"oi\":0}]}";
    }

    private static String backTick(long millis, double price) {
        return "{\"tkr\":\"\",\"tm\":" + (millis - EPOCH_1980) / 1000 + ",\"pr\":" + price + ",\"qt\":10,\"oi\":0}";
    }

    /**
     * One listener serving both connections: the first pushes tick A and drops the socket half a second
     * later (so the client has consumed A, as it would have in a real session long before a drop); the second
     * answers the TicksHistory gap-fill with B and C, then pushes D.
     */
    private static final class FlakyHub extends WebSocketListener {

        final AtomicInteger historyCalls = new AtomicInteger();
        private final long base;
        private int connection;
        private boolean handshaken;

        FlakyHub(long base) {
            this.base = base;
        }

        @Override
        public void onOpen(WebSocket ws, Response response) {
            connection++;
            handshaken = false;
        }

        @Override
        public void onMessage(WebSocket ws, String text) {
            if (!handshaken) {
                handshaken = true;
                ws.send("{}" + RS);
                return;
            }
            for (String record : text.split(String.valueOf(RS))) {
                if (record.isBlank()) {
                    continue;
                }
                String id = record.replaceAll(".*\"invocationId\":\"(\\d+)\".*", "$1");
                if (record.contains("\"target\":\"Ticks\"")) {
                    ws.send("{\"type\":3,\"invocationId\":\"" + id + "\"}" + RS);
                    if (connection == 1) {
                        ws.send(trade(base, 22001) + RS);
                        Thread dropper = new Thread(() -> {
                            try {
                                Thread.sleep(500);
                            } catch (InterruptedException ignored) {
                                return;
                            }
                            ws.close(1000, "dropped");
                        }, "fake-hub-dropper");
                        dropper.setDaemon(true);
                        dropper.start();
                    }
                } else if (record.contains("\"target\":\"TicksHistory\"")) {
                    historyCalls.incrementAndGet();
                    ws.send("{\"type\":3,\"invocationId\":\"" + id + "\",\"result\":["
                            + backTick(base + 30_000, 22002) + "," + backTick(base + 60_000, 22003) + "]}" + RS);
                    ws.send(trade(base + 90_000, 22004) + RS);
                }
            }
        }

        @Override
        public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
        }

        @Override
        public void onFailure(WebSocket ws, Throwable t, Response response) {
        }
    }
}
