package com.nqpulse.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.nqpulse.strategy.backtest.BacktestReplay;
import com.nqpulse.strategy.backtest.BacktestReplay.ReplayStatus;

/**
 * REST control surface for the backtest replay, driven by the chart UI's play/pause/speed controls.
 * Present only in backtest mode (live has no speed control). Each call returns the current
 * {@link ReplayStatus}; progress and state also stream over {@code /topic/replay/status}.
 */
@RestController
@RequestMapping("/api/replay")
@ConditionalOnProperty(name = "mode", havingValue = "backtest", matchIfMissing = true)
public class ReplayController {

    private final BacktestReplay replay;

    public ReplayController(BacktestReplay replay) {
        this.replay = replay;
    }

    @PostMapping("/start")
    public ReplayStatus start(
            @RequestParam(defaultValue = "50") long delayMs,
            @RequestParam(defaultValue = "1500") long maxBars,
            @RequestParam(defaultValue = "1") int tf) {
        return replay.start(delayMs, maxBars, tf);
    }

    @PostMapping("/tf")
    public ReplayStatus setTimeframe(@RequestParam int tf) {
        return replay.setTimeframe(tf);
    }

    @PostMapping("/pause")
    public ReplayStatus pause() {
        return replay.pause();
    }

    @PostMapping("/resume")
    public ReplayStatus resume() {
        return replay.resume();
    }

    @PostMapping("/stop")
    public ReplayStatus stop() {
        return replay.stop();
    }

    @PostMapping("/speed")
    public ReplayStatus setSpeed(@RequestParam long delayMs) {
        return replay.setSpeed(delayMs);
    }

    @GetMapping("/status")
    public ReplayStatus status() {
        return replay.status();
    }
}
