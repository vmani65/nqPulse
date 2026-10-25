package com.nqpulse.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Makes the UI's URL say which mode the app is running in: the chart is served at {@code /backtest} or
 * {@code /live}, never at a bare {@code /}. The root redirects to the active mode's path, and asking for the
 * other mode's path also redirects there, so the address bar can never claim a mode the process is not in.
 * The single-page app is the same bundle either way; the page reads the mode back off its own path.
 */
@Controller
public class ModeRouteController {

    static final String BACKTEST = "backtest";
    static final String LIVE = "live";

    private final String uiMode;

    public ModeRouteController(@Value("${mode:backtest}") String mode) {
        this.uiMode = uiModeFor(mode);
    }

    /**
     * Maps the launch mode onto the UI path. Only {@code live} has its own surface; every other mode
     * (backtest and the analysis runners) shows the backtest chart.
     */
    static String uiModeFor(String mode) {
        return LIVE.equalsIgnoreCase(mode) ? LIVE : BACKTEST;
    }

    @GetMapping("/")
    public String root() {
        return "redirect:/" + uiMode;
    }

    /** Serves the chart at the active mode's path; the other mode's path redirects to the active one. */
    @GetMapping({"/" + BACKTEST, "/" + LIVE})
    public String ui(HttpServletRequest request) {
        return route(request.getRequestURI().substring(1));
    }

    /** Pure routing rule, unit-tested: forward when the requested path is the active mode, else redirect. */
    String route(String requestedMode) {
        return requestedMode.equals(uiMode) ? "forward:/index.html" : "redirect:/" + uiMode;
    }
}
