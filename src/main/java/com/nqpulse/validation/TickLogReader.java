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
import java.util.Locale;
import java.util.Map;

/**
 * Parses the per-tick/per-refresh AmiBroker log produced by {@code breakout_printTickLogs.afl} — the
 * intrabar oracle. Each data row is one snapshot of the FORMING operating bar ({@code rowtype=T}) or the
 * frozen finals of a just-closed bar ({@code rowtype=F}), prefixed with capture metadata (seq, wall clock,
 * barcount) and then the same named columns as the per-bar log, so {@link ColumnDiff}'s field specs apply
 * unchanged. Reuses {@link AmiBarLogReader}'s column list and Null-sentinel mapping.
 *
 * <p>Robustness filters, because the log is appended across chart sessions: repeated header lines are
 * skipped (the first one indexes the columns); rows with {@code barcount} below {@code minBarCount} are
 * dropped (snapshots taken before the chart was set up on the full database); rows whose bar time is not on
 * the 15-minute grid are dropped (snapshots from a wrong-periodicity chart).
 */
public final class TickLogReader {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("d-MMM-yy hh:mm:ss a", Locale.ENGLISH);
    private static final long GRID_SECONDS = 900;

    /** One oracle snapshot: forming ({@code T}) or frozen final ({@code F}), capture order, bar start, columns. */
    public record TickRow(boolean isFinal, long seq, long barCount, long timeSec, Map<String, Double> cols) {
    }

    private TickLogReader() {
    }

    /** Reads all usable snapshots in file order, applying the session-noise filters described on the class. */
    public static List<TickRow> read(Path file, long minBarCount) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Map<String, Integer> index = null;
            List<TickRow> out = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("rowtype,")) {
                    if (index == null) {
                        index = headerIndex(line);
                    }
                    continue;
                }
                if (index == null || line.isEmpty()) {
                    continue;
                }
                TickRow row = parse(line, index, minBarCount);
                if (row != null) {
                    out.add(row);
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read tick log: " + file, e);
        }
    }

    /** Maps every needed column (the per-bar set plus the capture-metadata prefix) to its header position. */
    static Map<String, Integer> headerIndex(String header) {
        String[] names = header.split(",", -1);
        Map<String, Integer> pos = new HashMap<>();
        for (int i = 0; i < names.length; i++) {
            pos.put(names[i].trim(), i);
        }
        Map<String, Integer> index = new HashMap<>();
        for (String col : AmiBarLogReader.NEEDED) {
            Integer at = pos.get(col);
            if (at == null) {
                throw new IllegalArgumentException("Tick log is missing required column: " + col);
            }
            index.put(col, at);
        }
        for (String col : List.of("rowtype", "seq", "barcount", "datetime")) {
            Integer at = pos.get(col);
            if (at == null) {
                throw new IllegalArgumentException("Tick log is missing required column: " + col);
            }
            index.put(col, at);
        }
        return index;
    }

    /** Parses one data line, or returns {@code null} if it is malformed or fails the session-noise filters. */
    static TickRow parse(String line, Map<String, Integer> index, long minBarCount) {
        String[] f = line.split(",", -1);
        int dtAt = index.get("datetime");
        if (f.length <= dtAt) {
            return null;
        }
        long barCount = (long) Double.parseDouble(f[index.get("barcount")].trim());
        if (barCount < minBarCount) {
            return null;
        }
        long timeSec = LocalDateTime.parse(f[dtAt].trim(), STAMP).atZone(IST).toEpochSecond();
        if (timeSec % GRID_SECONDS != 0) {
            return null;
        }
        boolean isFinal = "F".equals(f[index.get("rowtype")].trim());
        long seq = (long) Double.parseDouble(f[index.get("seq")].trim());
        Map<String, Double> cols = new HashMap<>();
        for (String col : AmiBarLogReader.NEEDED) {
            cols.put(col, AmiBarLogReader.value(f[index.get(col)]));
        }
        return new TickRow(isFinal, seq, barCount, timeSec, cols);
    }
}
