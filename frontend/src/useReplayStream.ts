import { useEffect, useRef, useState } from 'react'
import { Client } from '@stomp/stompjs'
import type { ChartMessage, IndicatorMessage, ReplayStatus } from './types'

// Derived from the page origin, so it works when served by Spring (:8080) and via the Vite proxy.
const WS_URL = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws'

// Opens one STOMP connection, forwards chart + indicator messages, and tracks replay status.
// The handlers are held in refs so updating them never tears down the connection.
export function useReplayStream(onChart: (msg: ChartMessage) => void, onIndicators: (msg: IndicatorMessage) => void) {
  const [status, setStatus] = useState<ReplayStatus>({ state: 'IDLE', played: 0, computed: 0, delayMs: 50, tf: 1 })
  const [connected, setConnected] = useState(false)
  const onChartRef = useRef(onChart)
  const onIndicatorsRef = useRef(onIndicators)

  useEffect(() => {
    onChartRef.current = onChart
    onIndicatorsRef.current = onIndicators
  }, [onChart, onIndicators])

  useEffect(() => {
    const client = new Client({
      brokerURL: WS_URL,
      reconnectDelay: 3000,
      onConnect: () => {
        setConnected(true)
        client.subscribe('/topic/candles', (msg) => {
          try {
            onChartRef.current(JSON.parse(msg.body) as ChartMessage)
          } catch (e) {
            console.warn('chart parse error', e)
          }
        })
        client.subscribe('/topic/indicators', (msg) => {
          try {
            onIndicatorsRef.current(JSON.parse(msg.body) as IndicatorMessage)
          } catch (e) {
            console.warn('indicator parse error', e)
          }
        })
        client.subscribe('/topic/replay/status', (msg) => {
          try {
            setStatus(JSON.parse(msg.body) as ReplayStatus)
          } catch (e) {
            console.warn('status parse error', e)
          }
        })
      },
      onWebSocketClose: () => setConnected(false),
    })
    client.activate()
    return () => {
      client.deactivate()
    }
  }, [])

  return { status, connected }
}
