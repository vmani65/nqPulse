package com.nqpulse.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.nqpulse.strategy.live.LivePublisher;

/**
 * REST surface of live mode: a browser opening {@code /live} fetches the snapshot once, then follows the
 * STOMP topics. There are no controls — live has no start, speed or timeframe to set.
 */
@RestController
@RequestMapping("/api/live")
@ConditionalOnProperty(name = "mode", havingValue = "live")
public class LiveController {

    private final LivePublisher publisher;

    public LiveController(LivePublisher publisher) {
        this.publisher = publisher;
    }

    @GetMapping("/snapshot")
    public LiveSnapshot snapshot() {
        return publisher.snapshot();
    }
}
