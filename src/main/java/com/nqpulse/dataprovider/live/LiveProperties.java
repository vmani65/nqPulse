package com.nqpulse.dataprovider.live;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration for live mode, bound from {@code nqpulse.live.*}. The feed part: {@code baseUrl},
 * {@code apiKey} (a secret, supplied by the launcher's environment in prod as NQPULSE_LIVE_APIKEY — the
 * committed default is blank), {@code symbols} (NIFTY-1 only) and {@code httpTimeoutMs}, which bounds the
 * negotiate call and the socket connect; there is no poll interval because AccelPix pushes each trade.
 * The strategy part mirrors the validated backtest configuration so live runs the same engine setup:
 * {@code tf} (operating timeframe, minutes), {@code literal} (pct_hour mode; false = the owner's HHV
 * variant) and {@code stopLossAtr} (breakout.afl's StopLossATR). Only used when started with --mode=live.
 */
@ConfigurationProperties(prefix = "nqpulse.live")
public record LiveProperties(
        String baseUrl,
        String apiKey,
        List<String> symbols,
        long httpTimeoutMs,
        int tf,
        boolean literal,
        double stopLossAtr
) {
}
