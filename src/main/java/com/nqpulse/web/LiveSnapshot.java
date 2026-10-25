package com.nqpulse.web;

import java.util.List;

/**
 * Everything a browser needs to draw the live chart when it opens (or reconnects) mid-session: the closed
 * bars kept by the publisher (warm-up history and live bars, the forming bar last), their indicator points,
 * and the current status. Served by {@code GET /api/live/snapshot}; increments then arrive over STOMP.
 */
public record LiveSnapshot(List<CandleUpdate> candles, List<IndicatorBar> indicators, LiveStatus status) {
}
