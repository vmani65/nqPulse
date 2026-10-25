// Mirrors the server's web.CandleUpdate record. `time` is epoch SECONDS (Lightweight Charts).
export interface CandleUpdate {
  time: number
  open: number
  high: number
  low: number
  close: number
  signal: string | null
  // Live mode only: the strategy's position at this bar (LONG/SHORT/FLAT) for position colouring.
  position?: string | null
}

// Mirrors web.ChartUpdate: reset=true -> replace the whole series (setData); reset=false -> incremental.
export interface ChartMessage {
  reset: boolean
  candles: CandleUpdate[]
}

export type ReplayState = 'IDLE' | 'RUNNING' | 'PAUSED'

// Mirrors the server's BacktestReplay.ReplayStatus record.
export interface ReplayStatus {
  state: ReplayState
  played: number
  computed: number
  delayMs: number
  tf: number
}

// Mirrors web.IndicatorBar: a value is null where the indicator has no point yet (warm-up).
export interface IndicatorBar {
  time: number
  vwap: number | null
  upper: number | null
  lower: number | null
  // Live mode only: the frozen breakout levels the resting orders sit at.
  buyLevel?: number | null
  shortLevel?: number | null
}

// Mirrors web.IndicatorUpdate: reset=true -> replace the lines (setData); reset=false -> incremental.
export interface IndicatorMessage {
  reset: boolean
  bars: IndicatorBar[]
}

// Mirrors web.LiveStatus, pushed on /topic/live/status every 250ms and included in the snapshot.
export interface LiveStatus {
  state: 'STARTING' | 'WARMING' | 'LIVE' | 'FAILED'
  feedConnected: boolean
  position: 'LONG' | 'SHORT' | 'FLAT'
  entryPrice: number
  lastPrice: number | null
  lastTickMillis: number
  warmBars: number
  barsClosed: number
  ticksSeen: number
  ticksDropped: number
  longRegime: boolean
  buyLevel: number | null
  shortLevel: number | null
  trades: number
  reconstructedTrades: number
  tf: number
}

// Mirrors web.LiveSnapshot: what GET /api/live/snapshot returns for a browser joining mid-session.
export interface LiveSnapshot {
  candles: CandleUpdate[]
  indicators: IndicatorBar[]
  status: LiveStatus | null
}
