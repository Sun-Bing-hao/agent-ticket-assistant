import { ArrowUp, Database, RotateCcw, Square } from 'lucide-react'
import { clearAssistantSession } from '../api/client'
import { useAssistantStream } from '../hooks/useAssistantStream'
import { useAssistantStore } from '../stores/assistantStore'

export function Composer() {
  const { run, cancel } = useAssistantStream()
  const { userMessage, setUserMessage, streaming, sessionId, historyTurns, newSession } = useAssistantStore()

  const handleResetSession = () => {
    if (streaming) cancel()
    const oldSessionId = newSession()
    void clearAssistantSession(oldSessionId)
  }

  return (
    <div className="glass rounded-3xl p-4">
      <div className="mb-3 flex items-center justify-between border-b border-white/10 pb-2.5 text-xs text-slate-400">
        <span className="flex items-center gap-1.5 text-cyan-200">
          <Database size={13} />
          Redis 会话 {sessionId.slice(0, 11)} · 已记忆 {historyTurns} 轮
        </span>
        <button
          type="button"
          onClick={handleResetSession}
          className="flex items-center gap-1 rounded-full bg-white/10 px-2.5 py-1 text-slate-200 transition hover:bg-white/20"
          title="清空 Redis 会话记忆并开启新会话"
        >
          <RotateCcw size={12} /> 新会话
        </button>
      </div>
      <textarea
        value={userMessage}
        onChange={(event) => setUserMessage(event.target.value)}
        className="h-24 w-full resize-none bg-transparent text-base text-slate-100 outline-none placeholder:text-slate-500"
        placeholder="输入工单问题，支持多轮追问，例如先问“699的衣服是什么”，再说“帮我买一件它”"
      />
      <div className="flex items-center justify-between border-t border-white/10 pt-3">
        <div className="flex gap-2 text-xs text-slate-400">
          <span className="rounded-full bg-white/5 px-3 py-1">SSE 流式</span>
          <span className="rounded-full bg-white/5 px-3 py-1">Tool Calling</span>
          <span className="rounded-full bg-white/5 px-3 py-1">RAG</span>
        </div>
        <button
          onClick={streaming ? cancel : run}
          className="flex h-11 w-11 items-center justify-center rounded-2xl bg-gradient-to-br from-cyan-300 to-violet-400 text-slate-950 shadow-glow transition hover:scale-105"
        >
          {streaming ? <Square size={18} /> : <ArrowUp size={20} />}
        </button>
      </div>
    </div>
  )
}
