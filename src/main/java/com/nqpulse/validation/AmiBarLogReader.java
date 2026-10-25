package com.nqpulse.validation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the AmiBroker per-bar variable log produced by {@code breakout_printVariableLogs.afl} — a wide CSV
 * with one row per operating-timeframe bar and a header naming every intermediate AFL field. This is the
 * column-by-column oracle the {@link ColumnDiff} grades {@code BreakoutEngine} against.
 *
 * <p>Only the columns we actually diff (plus the OHLCV used to rebuild the engine's input bar) are kept; the
 * rest of the ~78 columns are ignored. Two AmiBroker conventions are normalised here: the empty/Null sentinel
 * {@code -1e10} (written as {@code -10000000000}) becomes {@code NaN} so it lines up with the engine's
 * AFL-null {@code NaN}; and the {@code datetime} column ({@code 01-Jan-19 09:15:00 AM}, IST) becomes epoch
 * seconds so each row can be matched to a {@link com.nqpulse.strategy.breakout.BarIndicators} by time.
 */
public final class AmiBarLogReader {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("dd-MMM-yy hh:mm:ss a", java.util.Locale.ENGLISH);
    private static final double NULL_SENTINEL_THRESHOLD = -1e9;

    /** The log columns the diff needs: OHLCV (to rebuild the engine input) plus every diffed indicator/signal. */
    static final List<String> NEEDED = List.of(
            "open", "high", "low", "close", "volume",
            "bars_so_far_today", "startbar", "newday", "newmonth",
            "vwap", "yvwap", "atrIntraday", "ATR14",
            "iHATR", "iHLR", "istate", "iPRBATR", "len", "lvwap",
            "h_hour", "l_hour", "pct_hour", "upper", "lower",
            "iBuy", "iBuy2", "iShort2",
            "iBuyPos", "iShortPos", "iBuy2High", "iShort2Low",
            "StopLong", "StopShort",
            "Buy_final", "Sell_final", "Short_final", "Cover_final");

    /** One parsed log row: its bar start time (epoch seconds) and the needed columns ({@code NaN} = AFL-null). */
    public record Row(long timeSec, Map<String, Double> cols) {
    }

    private AmiBarLogReader() {
    }

    /** Reads the whole per-bar log into rows in file order. The first line is the header and is consumed for the column index. */
    public static List<Row> read(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null) {
                throw new IllegalArgumentException("Empty per-bar log: " + file);
            }
            Map<String, Integer> index = headerIndex(header);
            List<Row> out = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                Row row = parse(line, index);
                if (row != null) {
                    out.add(row);
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read per-bar log: " + file, e);
        }
    }

    /** Maps each needed column name to its position in the header, failing loudly if a required column is missing. */
    static Map<String, Integer> headerIndex(String header) {
        String[] names = header.split(",", -1);
        Map<String, Integer> pos = new HashMap<>();
        for (int i = 0; i < names.length; i++) {
            pos.put(names[i].trim(), i);
        }
        Map<String, Integer> index = new HashMap<>();
        for (String col : NEEDED) {
            Integer at = pos.get(col);
            if (at == null) {
                throw new IllegalArgumentException("Per-bar log is missing required column: " + col);
            }
            index.put(col, at);
        }
        index.put("datetime", pos.get("datetime"));
        return index;
    }

    /** Parses one data line into a {@link Row}, or {@code null} if it is blank or has too few fields. */
    static Row parse(String line, Map<String, Integer> index) {
        if (line.isEmpty()) {
            return null;
        }
        String[] f = line.split(",", -1);
        Integer dtAt = index.get("datetime");
        if (dtAt == null || f.length <= dtAt) {
            return null;
        }
        long timeSec = LocalDateTime.parse(f[dtAt].trim(), STAMP).atZone(IST).toEpochSecond();
        Map<String, Double> cols = new HashMap<>();
        for (String col : NEEDED) {
            cols.put(col, value(f[index.get(col)]));
        }
        return new Row(timeSec, cols);
    }

    /** Parses one cell to a double, mapping AmiBroker's {@code -1e10} empty/Null sentinel to {@code NaN}. */
    static double value(String cell) {
        double v = Double.parseDouble(cell.trim());
        return v <= NULL_SENTINEL_THRESHOLD ? Double.NaN : v;
    }
}
