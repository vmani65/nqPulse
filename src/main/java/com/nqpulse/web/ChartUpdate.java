package com.nqpulse.web;

import java.util.List;

/**
 * One WebSocket message for the chart. {@code reset == true} means "replace everything" (sent on start
 * and on a timeframe switch) — the client does a full {@code setData}. {@code reset == false} is an
 * incremental batch — the client {@code update}s each candle (appending new bars or finalizing the
 * forming one).
 */
public record ChartUpdate(boolean reset, List<CandleUpdate> candles) {
}
