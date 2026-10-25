package com.nqpulse.dataprovider.live;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.nqpulse.dataprovider.backtest.Bar;
import tools.jackson.databind.JsonNode;

/**
 * AccelPix historical data, fetched as hub invocations over the LIVE stream connection (the vendor exposes
 * history as SignalR hub methods, not REST — decoded from the {@code pix-apidata} SDK — and allows only one
 * hub connection per api key, so the calls ride the {@link AccelpixTickProvider}'s socket via
 * {@link AccelpixTickProvider#invoke}). {@code IEod} returns intraday bars at a minute resolution for a date
 * range, including today's bars up to the current minute; {@code TicksHistory} returns every tick from a
 * cut-off time until now. Together they are the warm-up, same-day catch-up and reconnect gap-fill source for
 * live mode. Parsing is static and unit-tested; the round trip is tested against a fake hub; the row shapes
 * below were confirmed against the real hub (the SDK docs are out of date).
 *
 * <p><b>Row shapes as served.</b> {@code IEod} rows are {@code {td, op, hp, lp, cp, vol, oi}} with {@code td}
 * the bar's START as IST wall-clock without a zone ({@code 2026-10-23T09:15:00}). When the requested range
 * excludes today the server appends one placeholder row stamped today at 00:00, so rows outside the asked
 * range are dropped. History starts at a fixed date (~60 days back when probed) whatever range is asked.
 * {@code TicksHistory} rows are {@code {tkr, tm, pr, qt, oi}}: {@code tm} is the SAME clock as the live
 * stream (seconds since 1980-01-01 IST), {@code qt} the trade's quantity, {@code tkr} may be blank.
 */
public class AccelpixHistoryClient {

    private static final Logger log = LoggerFactory.getLogger(AccelpixHistoryClient.class);

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter CUTOFF = DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss");
    private static final long RESPONSE_TIMEOUT_MS = 180_000;

    static final String INTRADAY_METHOD = "IEod";
    static final String BACK_TICKS_METHOD = "TicksHistory";

    private final AccelpixTickProvider hub;
    private final String ticker;

    /** Rides the given (connected) stream; {@code ticker} is the instrument as the vendor names it (NIFTY-1). */
    public AccelpixHistoryClient(AccelpixTickProvider hub, String ticker) {
        this.hub = hub;
        this.ticker = ticker;
    }

    /**
     * Intraday bars of {@code resolutionMinutes} for the closed date range (IST calendar days, inclusive). When
     * {@code to} is today the range ends at the current minute and the last bar may still be forming.
     */
    public List<Bar> intradayBars(LocalDate from, LocalDate to, int resolutionMinutes) throws IOException {
        JsonNode result = invoke(INTRADAY_METHOD, ticker, DAY.format(from), DAY.format(to), String.valueOf(resolutionMinutes));
        return withinDays(toBars(result, ticker, resolutionMinutes), from, to);
    }

    /** Every tick from {@code fromIst} (IST wall-clock, inclusive) until the moment the server handles the call. */
    public List<Tick> backTicks(LocalDateTime fromIst) throws IOException {
        JsonNode result = invoke(BACK_TICKS_METHOD, ticker, CUTOFF.format(fromIst));
        return toTicks(result, ticker);
    }

    /** One invocation on the stream socket, awaited with a bound; hub and transport errors become IOExceptions. */
    JsonNode invoke(String method, Object... arguments) throws IOException {
        try {
            return hub.invoke(method, arguments).get(RESPONSE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            throw new IOException("AccelPix " + method + " failed: " + e.getCause().getMessage(), e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("AccelPix " + method + " timed out after " + RESPONSE_TIMEOUT_MS + " ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for AccelPix " + method);
        }
    }

    /** Keeps only bars starting within the IST calendar days {@code from..to}; drops the server's placeholder row. */
    static List<Bar> withinDays(List<Bar> bars, LocalDate from, LocalDate to) {
        long start = from.atStartOfDay(IST).toInstant().toEpochMilli();
        long end = to.plusDays(1).atStartOfDay(IST).toInstant().toEpochMilli();
        List<Bar> out = new ArrayList<>(bars.size());
        for (Bar bar : bars) {
            if (bar.windowStart() >= start && bar.windowStart() < end) {
                out.add(bar);
            }
        }
        if (out.size() != bars.size()) {
            log.debug("AccelPix IEod: dropped {} row(s) outside {}..{}", bars.size() - out.size(), from, to);
        }
        return out;
    }

    /** Maps {@code IEod} rows ({@code td, op, hp, lp, cp, vol, oi}) to bars; {@code td} is the IST bar start. */
    static List<Bar> toBars(JsonNode rows, String symbol, int resolutionMinutes) {
        List<Bar> out = new ArrayList<>();
        long span = resolutionMinutes * 60_000L;
        for (JsonNode row : rows) {
            long start = parseHubTime(row.path("td").asString(""));
            out.add(new Bar(symbol, start, start + span,
                    row.path("op").asDouble(0.0), row.path("hp").asDouble(0.0),
                    row.path("lp").asDouble(0.0), row.path("cp").asDouble(0.0),
                    row.path("vol").asLong(0), 0));
        }
        return out;
    }

    /**
     * Maps {@code TicksHistory} rows ({@code tkr, tm, pr, qt, oi}) to ticks on the stream's clock
     * ({@code tm} = seconds since 1980-01-01 IST); {@code qt} is the trade's quantity. The configured symbol
     * is used because {@code tkr} comes back blank.
     */
    static List<Tick> toTicks(JsonNode rows, String symbol) {
        List<Tick> out = new ArrayList<>();
        for (JsonNode row : rows) {
            out.add(new Tick(symbol, row.path("pr").asDouble(0.0), 0, 0, 0, 0, 0, 0,
                    row.path("qt").asLong(0), row.path("oi").asLong(0),
                    AccelpixTickProvider.toEpochMillis(row.path("tm").asLong(0))));
        }
        return out;
    }

    /**
     * The hub's bar timestamps: a zone-less ISO local date-time is IST wall-clock; one carrying an offset or
     * {@code Z} is taken at face value.
     */
    static long parseHubTime(String td) {
        if (td.endsWith("Z") || td.matches(".*[+-]\\d\\d:\\d\\d$")) {
            return OffsetDateTime.parse(td).toInstant().toEpochMilli();
        }
        return LocalDateTime.parse(td).atZone(IST).toInstant().toEpochMilli();
    }

    /** Formats an epoch-millis instant as the IST wall-clock the hub's cut-off argument expects. */
    static String cutoff(long epochMillis) {
        return CUTOFF.format(Instant.ofEpochMilli(epochMillis).atZone(IST).toLocalDateTime());
    }
}
