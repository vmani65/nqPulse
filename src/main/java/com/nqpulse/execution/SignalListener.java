package com.nqpulse.execution;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The single signal sink (SEAM 2), shared by both the backtest and live strategies for now. It just
 * logs each signal. Concrete on purpose — only one sink implementation exists, so there is no interface
 * yet (Idea Doc, Section 5). A real live-execution sink would be a sibling in this package later.
 */
@Component
public class SignalListener {

    private static final Logger log = LoggerFactory.getLogger(SignalListener.class);

    private static final DateTimeFormatter IST =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Kolkata"));

    public void onSignal(Signal signal) {
        log.info("{}", format(signal));
    }

    /** Builds the log line. Extracted so the formatting is unit-testable without capturing log output. */
    static String format(Signal signal) {
        return "SIGNAL  " + IST.format(Instant.ofEpochMilli(signal.timeMillis())) + " IST  "
                + signal.symbol() + " " + signal.type() + " @ " + String.format("%.2f", signal.price());
    }
}
