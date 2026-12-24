import { describe, expect, it } from 'vitest'
import { useAssistantStore } from './assistantStore'

describe('assistantStore', () => {
  it('appends final deltas and tracks history turns', () => {
    useAssistantStore.getState().reset()
    const initialSession = useAssistantStore.getState().sessionId
    expect(initialSession).toMatch(/^sess-/)

    useAssistantStore.getState().ingest({ type: 'workflow_started', message: 'started', payload: { historyTurns: 1 }, timestamp: new Date().toISOString() })
    useAssistantStore.getState().ingest({ type: 'final', message: 'hi', payload: { delta: 'hi', done: true }, timestamp: new Date().toISOString() })
    expect(useAssistantStore.getState().answer).toBe('hi')
    expect(useAssistantStore.getState().historyTurns).toBe(2)

    const oldSession = useAssistantStore.getState().newSession()
    expect(oldSession).toBe(initialSession)
    expect(useAssistantStore.getState().sessionId).not.toBe(initialSession)
    expect(useAssistantStore.getState().historyTurns).toBe(0)
  })
})
