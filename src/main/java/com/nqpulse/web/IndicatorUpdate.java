package com.nqpulse.web;

import java.util.List;

/**
 * One WebSocket message for the chart's indicator overlay lines (VWAP and the upper/lower bands), the line
 * counterpart of {@link ChartUpdate}. {@code reset == true} replaces each line's data; {@code reset == false}
 * appends/updates the latest points. Sent on {@code /topic/indicators}.
 */
public record IndicatorUpdate(boolean reset, List<IndicatorBar> bars) {
}
