import { useCallback, useRef, useState, type CSSProperties } from 'react'
import { CandleChart, ChartHandle } from './CandleChart'
import { LiveApp } from './LiveApp'
import { MODE } from './mode'
import { useReplayStream } from './useReplayStream'
import type { ChartMessage, IndicatorMessage } from './types'

function post(path: string) {
  return fetch(path, { method: 'POST' })
}

const TIMEFRAMES = [1, 5, 15]
const TF_LABELS: Record<number, string> = { 1: '1m', 5: '5m', 15: '15m' }

// Live mode has its own page (no replay controls); backtest keeps the replay toolbar below.
export function App() {
  return MODE === 'live' ? <LiveApp /> : <BacktestApp />
}

function BacktestApp() {
  const chartRef = useRef<ChartHandle>(null)
  const [delayMs, setDelayMs] = useState(50)
  const [timeframe, setTimeframe] = useState(1)
  const [maxBars, setMaxBars] = useState(1500)

  const onChart = useCallback((msg: ChartMessage) => {
    if (msg.reset) {
      chartRef.current?.setSeries(msg.candles)
    } else {
      chartRef.current?.updateCandles(msg.candles)
    }
  }, [])

  const onIndicators = useCallback((msg: IndicatorMessage) => {
    if (msg.reset) {
      chartRef.current?.setIndicators(msg.bars)
    } else {
      chartRef.current?.updateIndicators(msg.bars)
    }
  }, [])

  const { status, connected } = useReplayStream(onChart, onIndicators)

  const start = () => post(`/api/replay/start?delayMs=${delayMs}&maxBars=${maxBars}&tf=${timeframe}`)
  const changeSpeed = (value: number) => {
    setDelayMs(value)
    post(`/api/replay/speed?delayMs=${value}`)
  }
  const changeTimeframe = (tf: number) => {
    setTimeframe(tf)
    post(`/api/replay/tf?tf=${tf}`)
  }

  const badge =
    status.state === 'RUNNING' ? { text: '▶ PLAYING', bg: '#364fc7' }
      : status.state === 'PAUSED' ? { text: '⏸ PAUSED', bg: '#f9a825' }
      : { text: connected ? '● READY' : '○ OFFLINE', bg: connected ? '#26a69a' : '#ef5350' }

  return (
    <div style={S.root}>
      <div style={S.toolbar}>
        <div style={S.left}>
          <span style={S.brand}>nqPulse</span>
          <span style={S.symbol}>NIFTY</span>
          <span style={{ ...S.badge, background: badge.bg }}>{badge.text}</span>
          <span style={{ ...S.mode, background: '#455a64' }}>BACKTEST</span>
        </div>

        <div style={S.right}>
          <div style={S.tfGroup}>
            {TIMEFRAMES.map((tf) => (
              <button
                key={tf}
                onClick={() => changeTimeframe(tf)}
                style={{ ...S.tfBtn, ...(tf === timeframe ? S.tfActive : S.tfInactive) }}
              >
                {TF_LABELS[tf]}
              </button>
            ))}
          </div>

          <div style={S.divider} />

          <label style={S.label}>Bars</label>
          <input
            type="number" min={1} max={2000000} step={500} value={maxBars}
            onChange={(e) => setMaxBars(Number(e.target.value))}
            style={{ ...S.input, width: 86 }}
            title="1-min bars to replay from 2011-01-03. ~375 = 1 trading day. Full DB ≈ 1.27M."
          />
          <button style={S.btn} onClick={start}>Start</button>
          {status.state === 'RUNNING'
            ? <button style={S.btn} onClick={() => post('/api/replay/pause')}>Pause</button>
            : <button style={S.btn} onClick={() => post('/api/replay/resume')}>Resume</button>}
          <button style={S.btn} onClick={() => post('/api/replay/stop')}>Stop</button>

          <div style={S.divider} />

          <label style={S.label}>ms/bar</label>
          <input
            type="number" min={0} max={2000} step={1} value={delayMs}
            onChange={(e) => changeSpeed(Number(e.target.value))}
            style={{ ...S.input, width: 54 }}
          />
          <input
            type="range" min={0} max={200} value={delayMs}
            onChange={(e) => changeSpeed(Number(e.target.value))}
            style={{ width: 130 }}
          />
          <span style={S.progress}>
            {status.played.toLocaleString()} / {status.computed.toLocaleString()}
          </span>
        </div>
      </div>

      <div style={S.body}>
        <div style={S.chart}>
          <CandleChart ref={chartRef} />
        </div>
      </div>
    </div>
  )
}

export const S: Record<string, CSSProperties> = {
  root: {
    display: 'flex', flexDirection: 'column', height: '100vh', width: '100vw',
    background: '#ffffff', overflow: 'hidden',
    fontFamily: '-apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
  },
  toolbar: {
    display: 'flex', alignItems: 'center', justifyContent: 'space-between',
    padding: '0 12px', height: 42, borderBottom: '1px solid #e0e0e0', background: '#ffffff', flexShrink: 0,
  },
  left: { display: 'flex', alignItems: 'center', gap: 10 },
  brand: { fontWeight: 700, fontSize: 15, color: '#111' },
  symbol: { fontWeight: 700, fontSize: 14, color: '#111' },
  mode: { padding: '2px 8px', borderRadius: 3, color: '#fff', fontSize: 11, fontWeight: 700, letterSpacing: '1px' },
  right: { display: 'flex', alignItems: 'center', gap: 8 },
  badge: { padding: '2px 8px', borderRadius: 10, color: '#fff', fontSize: 11, fontWeight: 600, letterSpacing: '0.5px' },
  tfGroup: { display: 'flex', gap: 4 },
  tfBtn: { padding: '4px 10px', border: '1px solid #d0d0d0', borderRadius: 4, cursor: 'pointer', fontSize: 12, fontWeight: 600 },
  tfActive: { background: '#3949ab', color: '#ffffff', borderColor: '#3949ab' },
  tfInactive: { background: '#f5f5f5', color: '#555' },
  btn: { padding: '4px 10px', border: '1px solid #d0d0d0', borderRadius: 4, cursor: 'pointer', fontSize: 12, fontWeight: 600, background: '#f5f5f5', color: '#333' },
  input: { padding: '3px 6px', border: '1px solid #d0d0d0', borderRadius: 4, fontSize: 12 },
  label: { fontSize: 12, color: '#555' },
  divider: { width: 1, height: 20, background: '#e0e0e0' },
  progress: { fontSize: 12, color: '#999', fontVariantNumeric: 'tabular-nums', minWidth: 150, textAlign: 'right' },
  body: { flex: 1, minHeight: 0, display: 'flex' },
  chart: { flex: 1, minWidth: 0, overflow: 'hidden' },
}
