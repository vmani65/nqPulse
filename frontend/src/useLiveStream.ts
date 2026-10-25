import { useEffect, useRef, useState } from 'react'
import { Client } from '@stomp/stompjs'
import type { ChartMessage, IndicatorMessage, LiveStatus } from './types'

const WS_URL = (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws'

// Live-mode stream: one STOMP connection forwarding chart + indicator increments and the live status.
// onConnected fires on every (re)connect so the page can (re)load the snapshot and never show a gap.
export function useLiveStream(
  onChart: (msg: ChartMessage) => void,
  onIndicators: (msg: IndicatorMessage) => void,
  onConnected: () => void,
) {
  const [status, setStatus] = useState<LiveStatus | null>(null)
  const [connected, setConnected] = useState(false)
  const handlers = useRef({ onChart, onIndicators, onConnected })

  useEffect(() => {
    handlers.current = { onChart, onIndicators, onConnected }
  }, [onChart, onIndicators, onConnected])

  useEffect(() => {
    const client = new Client({
      brokerURL: WS_URL,
      reconnectDelay: 3000,
      onConnect: () => {
        setConnected(true)
        client.subscribe('/topic/candles', (msg) => handlers.current.onChart(JSON.parse(msg.body) as ChartMessage))
        client.subscribe('/topic/indicators', (msg) => handlers.current.onIndicators(JSON.parse(msg.body) as IndicatorMessage))
        client.subscribe('/topic/live/status', (msg) => setStatus(JSON.parse(msg.body) as LiveStatus))
        handlers.current.onConnected()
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
