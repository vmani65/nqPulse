import { useCallback, useRef } from 'react'
import { S } from './App'
import { CandleChart, ChartHandle } from './CandleChart'
import { useLiveStream } from './useLiveStream'
import type { ChartMessage, IndicatorMessage, LiveSnapshot, LiveStatus } from './types'

const IST = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
})

function px(v: number | null | undefined): string {
  return typeof v !== 'number' || Number.isNaN(v) ? '–' : v.toFixed(2)
}

// The live page: no controls. On every socket (re)connect it loads the snapshot (history + forming bar +
// status), then follows the increments. The toolbar reads the strategy's state off the pushed status.
export function LiveApp() {
  const chartRef = useRef<ChartHandle>(null)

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
  const loadSnapshot = useCallback(() => {
    fetch('/api/live/snapshot')
      .then((r) => r.json())
      .then((snap: LiveSnapshot) => {
        chartRef.current?.setSeries(snap.candles)
        chartRef.current?.setIndicators(snap.indicators)
      })
      .catch((e) => console.warn('snapshot failed', e))
  }, [])

  const { status, connected } = useLiveStream(onChart, onIndicators, loadSnapshot)

  const state = status?.state ?? 'STARTING'
  const stateColor = state === 'LIVE' ? '#26a69a' : state === 'FAILED' ? '#ef5350' : '#f9a825'
  const feed = status?.feedConnected ?? false
  const position = status?.position ?? 'FLAT'
  const positionColor = position === 'LONG' ? '#26a69a' : position === 'SHORT' ? '#e53935' : '#78909c'

  return (
    <div style={S.root}>
      <div style={S.toolbar}>
        <div style={S.left}>
          <span style={S.brand}>nqPulse</span>
          <span style={S.symbol}>NIFTY-1</span>
          <span style={{ ...S.mode, background: '#c62828' }}>LIVE</span>
          <span style={{ ...S.badge, background: connected ? stateColor : '#ef5350' }}>
            {connected ? state : '○ OFFLINE'}
          </span>
          <span style={{ ...S.badge, background: feed ? '#26a69a' : '#ef5350' }}>{feed ? '● FEED' : '○ NO FEED'}</span>
          <span style={{ ...S.badge, background: positionColor }}>
            {position}{position !== 'FLAT' && status ? ` @ ${px(status.entryPrice)}` : ''}
          </span>
        </div>

        <div style={S.right}>
          <Stat label="last" value={px(status?.lastPrice)} />
          <Stat label="buy lvl" value={px(status?.buyLevel)} color="#1b5e20" />
          <Stat label="short lvl" value={px(status?.shortLevel)} color="#b71c1c" />
          <Stat label="regime" value={status ? (status.longRegime ? 'LONG' : 'SHORT') : '–'} />
          <div style={S.divider} />
          <Stat label="tf" value={status ? `${status.tf}m` : '–'} />
          <Stat label="bars" value={status ? `${status.barsClosed}` : '–'} />
          <Stat label="ticks" value={status ? status.ticksSeen.toLocaleString() : '–'} />
          <Stat label="trades" value={status ? `${status.trades - status.reconstructedTrades} (+${status.reconstructedTrades} hist)` : '–'} />
          <span style={S.progress}>
            {status && status.lastTickMillis > 0 ? `tick ${IST.format(new Date(status.lastTickMillis))} IST` : 'no tick yet'}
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

function Stat({ label, value, color }: { label: string; value: string; color?: string }) {
  return (
    <span style={{ display: 'inline-flex', alignItems: 'baseline', gap: 4 }}>
      <span style={S.label}>{label}</span>
      <span style={{ fontSize: 12, fontWeight: 600, color: color ?? '#333', fontVariantNumeric: 'tabular-nums' }}>{value}</span>
    </span>
  )
}

export type { LiveStatus }
