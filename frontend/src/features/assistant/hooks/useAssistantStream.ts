import { useRef } from 'react'
import { assistantStreamUrl } from '../api/client'
import { useAssistantStore } from '../stores/assistantStore'
import type { AssistantEvent } from '../types'

export function useAssistantStream() {
  const sourceRef = useRef<EventSource | null>(null)
  const { userMessage, sessionId, start, stop, ingest } = useAssistantStore()

  const run = () => {
    sourceRef.current?.close()
    start()
    const source = new EventSource(assistantStreamUrl(userMessage, 'CUST-1001', '', sessionId))
    sourceRef.current = source

    const handle = (event: MessageEvent<string>) => {
      if (!event.data) return
      try {
        ingest(JSON.parse(event.data) as AssistantEvent)
      } catch (error) {
        console.error('Invalid SSE payload', error)
      }
    }

    const names = ['workflow_started', 'agent_started', 'agent_completed', 'tool_call', 'tool_result', 'knowledge_sources', 'ticket_created', 'ticket_updated', 'order_confirmation_required', 'order_created', 'trace', 'final', 'error']
    names.forEach((name) => source.addEventListener(name, handle as EventListener))
    source.onerror = () => {
      const current = useAssistantStore.getState()
      if (!current.answer && current.events.length === 0) {
        ingest({
          type: 'error',
          message: '连接已关闭或触发接口限流（429），请稍后重试',
          payload: {},
          timestamp: new Date().toISOString()
        })
      }
      stop()
      source.close()
    }
  }

  const cancel = () => {
    sourceRef.current?.close()
    stop()
  }

  return { run, cancel }
}
