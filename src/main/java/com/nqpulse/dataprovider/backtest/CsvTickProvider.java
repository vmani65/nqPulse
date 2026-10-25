package com.nqpulse.dataprovider.backtest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;

import com.nqpulse.dataprovider.live.Tick;

/**
 * Streams historical ticks from a NIFTY tick CSV (the {@code F:\NIFTY Data} shredder output) as
 * live-shaped {@link Tick}s, so the exact {@code TickBarAdapter} path that will run live can be exercised
 * over real history. Forward-only and line-buffered: it never loads the whole (multi-GB) file — the caller
 * stops once it has enough bars.
 *
 * <p>CSV columns are {@code Ticker,Date,Time,Close,Volume}; {@code Date}/{@code Time} are IST local
 * ({@code 2011-01-03}, {@code 09:15:00.000}), {@code Close} is the trade price (mapped to {@code ltp}), and
 * {@code Volume} is the per-tick increment (mapped to {@code volume}). The header row and any other-symbol
 * rows are skipped by {@link #parse} returning null; the remaining {@link Tick} fields are unused (0).
 */
public class CsvTickProvider implements AutoCloseable {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
            .appendPattern("HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.MILLI_OF_SECOND, 1, 3, true).optionalEnd()
            .toFormatter();

    private final BufferedReader reader;
    private final String symbol;

    public CsvTickProvider(String csvPath, String symbol) {
        this.symbol = symbol;
        try {
            this.reader = Files.newBufferedReader(Path.of(csvPath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to open tick CSV: " + csvPath, e);
        }
    }

    /** Next matching tick in file order, or {@code null} at end of file. Header/blank/other-symbol rows are skipped. */
    public Tick next() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                Tick tick = parse(line, symbol);
                if (tick != null) {
                    return tick;
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed reading tick CSV", e);
        }
    }

    /**
     * Parses one CSV row into a {@link Tick}, or {@code null} if it is blank, malformed, the header, or a
     * different symbol. Date+Time are read as IST and converted to an epoch-millis timestamp. Static and
     * side-effect free so it can be unit-tested directly.
     */
    static Tick parse(String line, String symbol) {
        if (line.isEmpty()) {
            return null;
        }
        String[] f = line.split(",");
        if (f.length < 5 || !f[0].equals(symbol)) {
            return null;
        }
        long ts = LocalDate.parse(f[1].trim())
                .atTime(LocalTime.parse(f[2].trim(), TIME))
                .atZone(IST).toInstant().toEpochMilli();
        double price = Double.parseDouble(f[3].trim());
        long vol = Long.parseLong(f[4].trim());
        return new Tick(symbol, price, 0, 0, 0, 0, 0, 0, vol, 0, ts);
    }

    @Override
    public void close() {
        try {
            reader.close();
        } catch (IOException ignored) {
        }
    }
}
