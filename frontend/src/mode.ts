// The server serves this page at /backtest or /live (and redirects everything else there), so the path is
// the authoritative mode. Anything else (e.g. the Vite dev server at /) is treated as backtest.
export type Mode = 'backtest' | 'live'

export const MODE: Mode = location.pathname.replace(/^\/+|\/+$/g, '') === 'live' ? 'live' : 'backtest'

document.title = `nqPulse · ${MODE}`
