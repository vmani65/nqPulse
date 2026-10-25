import { forwardRef, useEffect, useImperativeHandle, useRef } from 'react'
import {
  CandlestickSeries, createChart, createSeriesMarkers, CandlestickData, CrosshairMode, IChartApi, ISeriesApi,
  ISeriesMarkersPluginApi, LineData, LineSeries, LineStyle, LineType, SeriesMarker, TickMarkType, Time, UTCTimestamp,
} from 'lightweight-charts'
import type { CandleUpdate, IndicatorBar } from './types'

const LONG_COLORS = { color: '#ffffff', borderColor: '#26a69a', wickColor: '#26a69a' }
const SHORT_COLORS = { color: '#e53935', borderColor: '#e53935', wickColor: '#e53935' }

export interface ChartHandle {
  setSeries: (candles: CandleUpdate[]) => void
  updateCandles: (candles: CandleUpdate[]) => void
  setIndicators: (bars: IndicatorBar[]) => void
  updateIndicators: (bars: IndicatorBar[]) => void
}

// Live bars carry the strategy's position and are coloured by it (afl-bridge style: long = hollow/green,
// short = solid red); without a position the series' own up/down colouring applies.
function toBar(c: CandleUpdate): CandlestickData {
  const bar: CandlestickData = { time: c.time as UTCTimestamp, open: c.open, high: c.high, low: c.low, close: c.close }
  if (c.position === 'LONG') {
    return { ...bar, ...LONG_COLORS }
  }
  if (c.position === 'SHORT') {
    return { ...bar, ...SHORT_COLORS }
  }
  return bar
}

// Builds line points from one indicator field, dropping bars where it is null (warm-up gaps).
function linePoints(bars: IndicatorBar[], pick: (b: IndicatorBar) => number | null): LineData[] {
  const out: LineData[] = []
  for (const b of bars) {
    const v = pick(b)
    if (v != null) {
      out.push({ time: b.time as UTCTimestamp, value: v })
    }
  }
  return out
}

// BUY (long entry) and COVER (short exit) are bullish -> green up-arrow below the bar;
// SELL (long exit) and SHORT (short entry) are bearish -> red down-arrow above.
function markerFor(c: CandleUpdate): SeriesMarker<Time> {
  const bullish = c.signal === 'BUY' || c.signal === 'COVER'
  return {
    time: c.time as UTCTimestamp,
    position: bullish ? 'belowBar' : 'aboveBar',
    color: bullish ? '#26a69a' : '#ef5350',
    shape: bullish ? 'arrowUp' : 'arrowDown',
    text: c.signal ?? '',
  }
}

// Formats axis ticks and the crosshair label in IST (the market's timezone).
function ist(epochSec: number, opts: Intl.DateTimeFormatOptions): string {
  return new Date(epochSec * 1000).toLocaleString('en-IN', { ...opts, timeZone: 'Asia/Kolkata' })
}

// A candlestick chart driven imperatively. Candles arrive already aggregated by the server, so this just
// renders them: setSeries() replaces everything (start / timeframe switch); updateCandles() appends or
// finalizes the forming bar. Styled like afl-bridge: hollow green-up / solid red-down candles, IST axis.
export const CandleChart = forwardRef<ChartHandle>((_props, ref) => {
  const containerRef = useRef<HTMLDivElement>(null)
  const chartRef = useRef<IChartApi | null>(null)
  const seriesRef = useRef<ISeriesApi<'Candlestick'> | null>(null)
  const vwapRef = useRef<ISeriesApi<'Line'> | null>(null)
  const upperRef = useRef<ISeriesApi<'Line'> | null>(null)
  const lowerRef = useRef<ISeriesApi<'Line'> | null>(null)
  const buyLevelRef = useRef<ISeriesApi<'Line'> | null>(null)
  const shortLevelRef = useRef<ISeriesApi<'Line'> | null>(null)
  const markersRef = useRef<Map<number, SeriesMarker<Time>>>(new Map())
  const markersPluginRef = useRef<ISeriesMarkersPluginApi<Time> | null>(null)
  const fittedRef = useRef(false)

  // Lightweight Charts v5 moved markers off the series into a plugin; it is created once with the series.
  function applyMarkers() {
    const sorted = [...markersRef.current.values()].sort((a, b) => (a.time as number) - (b.time as number))
    markersPluginRef.current?.setMarkers(sorted)
  }

  useImperativeHandle(ref, () => ({
    setSeries: (candles) => {
      const series = seriesRef.current
      if (!series) {
        return
      }
      series.setData(candles.map(toBar))
      markersRef.current = new Map(candles.filter((c) => c.signal).map((c) => [c.time, markerFor(c)]))
      applyMarkers()
      fittedRef.current = false
      if (candles.length > 0) {
        chartRef.current?.timeScale().fitContent()
        fittedRef.current = true
      }
    },
    updateCandles: (candles) => {
      const series = seriesRef.current
      if (!series || candles.length === 0) {
        return
      }
      let markersChanged = false
      for (const c of candles) {
        series.update(toBar(c))
        if (c.signal) {
          markersRef.current.set(c.time, markerFor(c))
          markersChanged = true
        }
      }
      if (markersChanged) {
        applyMarkers()
      }
      if (!fittedRef.current) {
        fittedRef.current = true
        chartRef.current?.timeScale().fitContent()
      }
    },
    setIndicators: (bars) => {
      vwapRef.current?.setData(linePoints(bars, (b) => b.vwap))
      upperRef.current?.setData(linePoints(bars, (b) => b.upper))
      lowerRef.current?.setData(linePoints(bars, (b) => b.lower))
      buyLevelRef.current?.setData(linePoints(bars, (b) => b.buyLevel ?? null))
      shortLevelRef.current?.setData(linePoints(bars, (b) => b.shortLevel ?? null))
    },
    updateIndicators: (bars) => {
      for (const b of bars) {
        if (b.vwap != null) {
          vwapRef.current?.update({ time: b.time as UTCTimestamp, value: b.vwap })
        }
        if (b.upper != null) {
          upperRef.current?.update({ time: b.time as UTCTimestamp, value: b.upper })
        }
        if (b.lower != null) {
          lowerRef.current?.update({ time: b.time as UTCTimestamp, value: b.lower })
        }
        if (b.buyLevel != null) {
          buyLevelRef.current?.update({ time: b.time as UTCTimestamp, value: b.buyLevel })
        }
        if (b.shortLevel != null) {
          shortLevelRef.current?.update({ time: b.time as UTCTimestamp, value: b.shortLevel })
        }
      }
    },
  }))

  useEffect(() => {
    const container = containerRef.current
    if (!container) {
      return
    }
    const chart = createChart(container, {
      width: container.clientWidth,
      height: container.clientHeight,
      layout: { background: { color: '#ffffff' }, textColor: '#333333', fontSize: 12 },
      grid: { vertLines: { color: '#f0f0f0' }, horzLines: { color: '#f0f0f0' } },
      crosshair: { mode: CrosshairMode.Magnet },
      rightPriceScale: { borderColor: '#e0e0e0', scaleMargins: { top: 0.08, bottom: 0.08 } },
      timeScale: {
        borderColor: '#e0e0e0',
        timeVisible: true,
        secondsVisible: false,
        tickMarkFormatter: (time: number, tickMarkType: TickMarkType) => {
          if (tickMarkType === TickMarkType.Time || tickMarkType === TickMarkType.TimeWithSeconds) {
            return ist(time, { hour: '2-digit', minute: '2-digit', hour12: false })
          }
          if (tickMarkType === TickMarkType.DayOfMonth) {
            return ist(time, { day: '2-digit', month: 'short' })
          }
          if (tickMarkType === TickMarkType.Month) {
            return ist(time, { month: 'short', year: 'numeric' })
          }
          return ist(time, { year: 'numeric' })
        },
      },
      localization: {
        locale: 'en-IN',
        timeFormatter: (time: number) =>
          ist(time, { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false }),
      },
    })
    const series = chart.addSeries(CandlestickSeries, {
      upColor: '#ffffff',
      downColor: '#e53935',
      borderUpColor: '#26a69a',
      borderDownColor: '#e53935',
      wickUpColor: '#26a69a',
      wickDownColor: '#e53935',
    })
    const markersPlugin = createSeriesMarkers(series, [])
    const lineOpts = { lineWidth: 1 as const, priceLineVisible: false, lastValueVisible: false, crosshairMarkerVisible: false }
    const vwap = chart.addSeries(LineSeries, { ...lineOpts, color: '#2962ff' })
    const upper = chart.addSeries(LineSeries, { ...lineOpts, color: '#26a69a' })
    const lower = chart.addSeries(LineSeries, { ...lineOpts, color: '#ef5350' })
    const levelOpts = { ...lineOpts, lineStyle: LineStyle.Dashed, lineType: LineType.WithSteps }
    const buyLevel = chart.addSeries(LineSeries, { ...levelOpts, color: '#1b5e20' })
    const shortLevel = chart.addSeries(LineSeries, { ...levelOpts, color: '#b71c1c' })
    const observer = new ResizeObserver(() => {
      chart.applyOptions({ width: container.clientWidth, height: container.clientHeight })
    })
    observer.observe(container)
    chartRef.current = chart
    seriesRef.current = series
    markersPluginRef.current = markersPlugin
    vwapRef.current = vwap
    upperRef.current = upper
    lowerRef.current = lower
    buyLevelRef.current = buyLevel
    shortLevelRef.current = shortLevel
    return () => {
      observer.disconnect()
      chart.remove()
    }
  }, [])

  return <div ref={containerRef} style={{ width: '100%', height: '100%' }} />
})

CandleChart.displayName = 'CandleChart'
