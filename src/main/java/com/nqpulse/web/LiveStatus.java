package com.nqpulse.web;

/**
 * The live session as the UI sees it, pushed on {@code /topic/live/status} and included in the snapshot.
 * {@code state} is STARTING / WARMING / LIVE / FAILED; {@code feedConnected} is the stream socket; the
 * rest mirrors {@code LiveSessionCore.Status}. Levels are {@code null} until the first bar has closed and
 * {@code lastPrice} until the first tick (never NaN: Jackson would write it as a string and break the page).
 */
public record LiveStatus(
        String state,
        boolean feedConnected,
        String position,
        double entryPrice,
        Double lastPrice,
        long lastTickMillis,
        int warmBars,
        int barsClosed,
        long ticksSeen,
        long ticksDropped,
        boolean longRegime,
        Double buyLevel,
        Double shortLevel,
        int trades,
        int reconstructedTrades,
        int tf
) {
}
