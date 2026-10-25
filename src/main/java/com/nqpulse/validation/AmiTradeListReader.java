package com.nqpulse.validation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses an AmiBroker backtest trade-report export (tab-separated) into {@link AmiTrade}s. The columns are
 * {@code Symbol, Trade, Date, Price, Ex.date, Ex.Price, …}; dates look like {@code 24-Jan-19 09:30:00 AM}
 * and are read as IST. The header row and blanks are skipped. Static {@link #parse} is unit-tested directly.
 */
public final class AmiTradeListReader {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("dd-MMM-yy hh:mm:ss a", Locale.ENGLISH);

    private AmiTradeListReader() {
    }

    /** Reads the whole trade-report file into trades, in file order. */
    public static List<AmiTrade> read(Path file) {
        try {
            List<AmiTrade> out = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                AmiTrade trade = parse(line);
                if (trade != null) {
                    out.add(trade);
                }
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read AmiBroker trade list: " + file, e);
        }
    }

    /** Parses one report row into a trade, or {@code null} for the header, a blank line, or a non-Long/Short row. */
    static AmiTrade parse(String line) {
        if (line.isEmpty()) {
            return null;
        }
        String[] f = line.split("\t");
        if (f.length < 6 || !(f[1].equals("Long") || f[1].equals("Short"))) {
            return null;
        }
        boolean isLong = f[1].equals("Long");
        long entrySec = epochSeconds(f[2].trim());
        double entryPrice = Double.parseDouble(f[3].trim());
        long exitSec = epochSeconds(f[4].trim());
        double exitPrice = Double.parseDouble(f[5].trim());
        return new AmiTrade(isLong, entrySec, entryPrice, exitSec, exitPrice);
    }

    private static long epochSeconds(String stamp) {
        return LocalDateTime.parse(stamp, STAMP).atZone(IST).toEpochSecond();
    }
}
