package com.nqpulse.dataprovider.backtest;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;

import com.nqpulse.dataprovider.live.Tick;

/**
 * Streams historical ticks from a NIFTY tick CSV (the {@code F:\NIFTY Data} shredder output) as
 * live-shaped {@link Tick}s, so the exact {@code TickBarAdapter} path that will run live can be exercised
 * over real history. Forward-only and buffered: it never loads the whole (multi-GB) file — the caller
 * stops once it has enough bars.
 *
 * <p>CSV columns are {@code Ticker,Date,Time,Close,Volume}; {@code Date}/{@code Time} are IST local
 * ({@code 2011-01-03}, {@code 09:15:00.000}), {@code Close} is the trade price (mapped to {@code ltp}), and
 * {@code Volume} is the per-tick increment (mapped to {@code volume}). The header row and any other-symbol
 * rows are skipped by {@link #parse} returning null; the remaining {@link Tick} fields are unused (0).
 *
 * <p><b>Parsing is by hand, not {@code java.time}.</b> A full-history run reads tens of millions of rows, and
 * {@code LocalDate.parse + LocalTime.parse + atZone} cost ~1 µs per row against ~0.13 µs for scanning the
 * fixed-width fields directly. The date is parsed with {@code java.time} only when it changes (once per day,
 * cached as the day's IST midnight in epoch millis); the time is read digit by digit; the price keeps the JDK's
 * exact {@code Double.parseDouble} so values are bit-identical to the old path. Reads go through a 1 MB buffer
 * so the multi-GB file is pulled in large blocks.
 */
public class CsvTickProvider implements AutoCloseable {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int READ_BUFFER_BYTES = 1 << 20;

    /** Remembers the last row's date and that IST day's midnight, so consecutive rows skip the date parse. */
    static final class DayCache {
        private String day;
        private long dayStartMillis;
    }

    private final BufferedReader reader;
    private final String symbol;
    private final DayCache days = new DayCache();

    public CsvTickProvider(String csvPath, String symbol) {
        this.symbol = symbol;
        try {
            this.reader = new BufferedReader(new InputStreamReader(
                    new BufferedInputStream(Files.newInputStream(Path.of(csvPath)), READ_BUFFER_BYTES),
                    StandardCharsets.UTF_8), READ_BUFFER_BYTES);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to open tick CSV: " + csvPath, e);
        }
    }

    /** Next matching tick in file order, or {@code null} at end of file. Header/blank/other-symbol rows are skipped. */
    public Tick next() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                Tick tick = parse(line, symbol, days);
                if (tick != null) {
                    return tick;
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed reading tick CSV", e);
        }
    }

    /** Stateless form of {@link #parse(String, String, DayCache)} for tests and one-off rows. */
    static Tick parse(String line, String symbol) {
        return parse(line, symbol, new DayCache());
    }

    /**
     * Parses one CSV row into a {@link Tick}, or {@code null} if it is blank, malformed (fewer than five
     * columns), the header, or a different symbol. Date+Time are read as IST and converted to an epoch-millis
     * timestamp. A row whose fields are not well-formed digits throws {@link NumberFormatException}, as the old
     * {@code java.time} path threw on malformed dates. Static and side-effect free apart from the day cache.
     */
    static Tick parse(String line, String symbol, DayCache days) {
        if (line.isEmpty()) {
            return null;
        }
        int c1 = line.indexOf(',');
        if (c1 != symbol.length() || !line.startsWith(symbol)) {
            return null;
        }
        int c2 = line.indexOf(',', c1 + 1);
        int c3 = c2 < 0 ? -1 : line.indexOf(',', c2 + 1);
        int c4 = c3 < 0 ? -1 : line.indexOf(',', c3 + 1);
        if (c4 < 0) {
            return null;
        }
        int c5 = line.indexOf(',', c4 + 1);
        int volumeEnd = c5 < 0 ? line.length() : c5;

        long ts = dayStart(line, c1 + 1, c2, days) + millisOfDay(line, c2 + 1, c3);
        double price = Double.parseDouble(line.substring(c3 + 1, c4));
        int vs = skipSpaces(line, c4 + 1, volumeEnd);
        int ve = trimEnd(line, vs, volumeEnd);
        long vol = Long.parseLong(line, vs, ve, 10);
        return new Tick(symbol, price, 0, 0, 0, 0, 0, 0, vol, 0, ts);
    }

    /** IST midnight (epoch millis) of the {@code yyyy-MM-dd} in {@code line[from, to)}, parsed only when it differs from the cached day. */
    private static long dayStart(String line, int from, int to, DayCache days) {
        int s = skipSpaces(line, from, to);
        int e = trimEnd(line, s, to);
        String cached = days.day;
        if (cached == null || cached.length() != e - s || !line.regionMatches(s, cached, 0, cached.length())) {
            String day = line.substring(s, e);
            days.day = day;
            days.dayStartMillis = LocalDate.parse(day).atStartOfDay(IST).toInstant().toEpochMilli();
        }
        return days.dayStartMillis;
    }

    /** Millis since midnight of an {@code HH:mm:ss[.f[f[f]]]} field in {@code line[from, to)}; the fraction is a fraction of a second. */
    private static long millisOfDay(String line, int from, int to) {
        int s = skipSpaces(line, from, to);
        int e = trimEnd(line, s, to);
        if (e - s < 8 || line.charAt(s + 2) != ':' || line.charAt(s + 5) != ':') {
            throw new NumberFormatException("bad time field: " + line.substring(s, e));
        }
        int hour = digit(line, s) * 10 + digit(line, s + 1);
        int minute = digit(line, s + 3) * 10 + digit(line, s + 4);
        int second = digit(line, s + 6) * 10 + digit(line, s + 7);
        int millis = 0;
        if (e - s > 8) {
            if (line.charAt(s + 8) != '.' || e - s > 12) {
                throw new NumberFormatException("bad time field: " + line.substring(s, e));
            }
            int scale = 100;
            for (int p = s + 9; p < e; p++) {
                millis += digit(line, p) * scale;
                scale /= 10;
            }
        }
        return ((hour * 60L + minute) * 60L + second) * 1000L + millis;
    }

    private static int digit(String line, int at) {
        char c = line.charAt(at);
        if (c < '0' || c > '9') {
            throw new NumberFormatException("expected a digit at " + at + " in: " + line);
        }
        return c - '0';
    }

    private static int skipSpaces(String line, int from, int to) {
        while (from < to && line.charAt(from) == ' ') {
            from++;
        }
        return from;
    }

    private static int trimEnd(String line, int from, int to) {
        while (to > from && line.charAt(to - 1) == ' ') {
            to--;
        }
        return to;
    }

    @Override
    public void close() {
        try {
            reader.close();
        } catch (IOException _) {
        }
    }
}
