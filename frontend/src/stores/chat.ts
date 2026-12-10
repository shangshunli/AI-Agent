import { defineStore } from 'pinia'
import { ref } from 'vue'
import { clearSession, fetchModels, fetchSession, fetchSessions, streamChat } from '../api/agent'
import type { AgentEvent, HistoryMessage, ModelDescriptor, SessionSummary, ToolInvocation } from '../types'

export interface ToolCallView extends ToolInvocation {
  pending: boolean
}

export interface StepView {
  iteration: number
  reasoning: string
  toolCalls: ToolCallView[]
}

export interface ChatMessageView {
  id: number
  role: 'user' | 'assistant'
  content: string
  steps: StepView[]
  loading: boolean
  reachedLimit: boolean
  error: string
}

export function modelKey(model: ModelDescriptor): string {
  return `${model.provider}:${model.model}`
}

export const useChatStore = defineStore('chat', () => {
  const models = ref<ModelDescriptor[]>([])
  const selected = ref('')
  const sessions = ref<SessionSummary[]>([])
  const activeSessionId = ref('')
  const messages = ref<ChatMessageView[]>([])
  const running = ref(false)
  const loadError = ref('')

  let controller: AbortController | null = null
  let sequence = 0

  async function loadModels(): Promise<void> {
    try {
      models.value = await fetchModels()
      if (!selected.value && models.value.length > 0) {
        selected.value = modelKey(models.value[0])
      }
    } catch (error) {
      loadError.value = error instanceof Error ? error.message : '加载模型列表失败'
    }
  }

  async function loadSessions(): Promise<void> {
    try {
      sessions.value = await fetchSessions()
    } catch (error) {
      loadError.value = error instanceof Error ? error.message : '加载会话列表失败'
    }
  }

  function newSession(): void {
    if (running.value) {
      return
    }
    activeSessionId.value = ''
    messages.value = []
  }

  async function openSession(sessionId: string): Promise<void> {
    if (running.value || sessionId === activeSessionId.value) {
      return
    }
    try {
      const detail = await fetchSession(sessionId)
      activeSessionId.value = sessionId
      messages.value = toViews(detail.messages)
    } catch (error) {
      loadError.value = error instanceof Error ? error.message : '加载会话失败'
    }
  }

  async function deleteSession(sessionId: string): Promise<void> {
    if (running.value) {
      return
    }
    try {
      await clearSession(sessionId)
      if (sessionId === activeSessionId.value) {
        activeSessionId.value = ''
        messages.value = []
      }
      await loadSessions()
    } catch (error) {
      loadError.value = error instanceof Error ? error.message : '删除会话失败'
    }
  }

  async function send(prompt: string): Promise<void> {
    const text = prompt.trim()
    if (running.value || !text || !selected.value) {
      return
    }
    const [provider, model] = selected.value.split(':')

    messages.value.push(createView('user', text))
    const reply: ChatMessageView = createView('assistant', '')
    reply.loading = true
    messages.value.push(reply)
    const view = messages.value[messages.value.length - 1]

    running.value = true
    controller = new AbortController()
    try {
      await streamChat(
        { provider, model, prompt: text, sessionId: activeSessionId.value || undefined },
        (event) => handleEvent(view, event),
        controller.signal
      )
    } catch (error) {
      if (error instanceof DOMException && error.name === 'AbortError') {
        view.error = '已停止'
      } else {
        view.error = error instanceof Error ? error.message : '请求失败'
      }
    } finally {
      view.loading = false
      running.value = false
      controller = null
      await loadSessions()
    }
  }

  function handleEvent(reply: ChatMessageView, event: AgentEvent): void {
    const data = event.data ?? {}
    switch (event.type) {
      case 'ITERATION':
        reply.steps.push({ iteration: data.iteration, reasoning: '', toolCalls: [] })
        break
      case 'TOKEN':
        reply.content += data.delta ?? ''
        break
      case 'REASONING': {
        const step = currentStep(reply)
        if (step) {
          step.reasoning += data.delta ?? ''
        }
        break
      }
      case 'TOOL_CALL':
        currentStep(reply)?.toolCalls.push({
          id: data.id,
          name: data.name,
          arguments: data.arguments,
          output: '',
          success: true,
          durationMs: 0,
          pending: true
        })
        break
      case 'TOOL_RESULT': {
        const call = findCall(reply, data.id)
        if (call) {
          call.output = data.output
          call.success = data.success
          call.durationMs = data.durationMs
          call.pending = false
        }
        break
      }
      case 'DONE':
        if (data.sessionId) {
          activeSessionId.value = data.sessionId
        }
        if (!reply.content) {
          reply.content = data.answer ?? ''
        }
        reply.reachedLimit = Boolean(data.reachedLimit)
        break
      case 'ERROR':
        reply.error = data.message ?? '执行失败'
        break
    }
  }

  function createView(role: 'user' | 'assistant', content: string): ChatMessageView {
    return {
      id: ++sequence,
      role,
      content,
      steps: [],
      loading: false,
      reachedLimit: false,
      error: ''
    }
  }

  function toViews(history: HistoryMessage[]): ChatMessageView[] {
    const views: ChatMessageView[] = []
    let assistant: ChatMessageView | null = null
    let iteration = 0
    for (const message of history) {
      if (message.role === 'USER') {
        assistant = null
        iteration = 0
        views.push(createView('user', message.content ?? ''))
      } else if (message.role === 'ASSISTANT') {
        assistant = createView('assistant', message.content ?? '')
        views.push(assistant)
        iteration++
        if (message.toolCalls.length > 0 || message.reasoning) {
          assistant.steps.push({
            iteration,
            reasoning: message.reasoning ?? '',
            toolCalls: message.toolCalls.map((call) => ({
              id: call.id,
              name: call.name,
              arguments: call.arguments,
              output: '',
              success: true,
              durationMs: 0,
              pending: false
            }))
          })
        }
      } else if (message.role === 'TOOL' && assistant) {
        const call = assistant.steps
          .flatMap((step) => step.toolCalls)
          .find((item) => item.id === message.toolCallId)
        if (call) {
          call.output = message.content ?? ''
        }
      }
    }
    return views
  }

  function currentStep(reply: ChatMessageView): StepView | undefined {
    return reply.steps[reply.steps.length - 1]
  }

  function findCall(reply: ChatMessageView, id: string): ToolCallView | undefined {
    for (const step of reply.steps) {
      const call = step.toolCalls.find((item) => item.id === id)
      if (call) {
        return call
      }
    }
    return undefined
  }

  function stop(): void {
    controller?.abort()
  }

  return {
    models,
    selected,
    sessions,
    activeSessionId,
    messages,
    running,
    loadError,
    loadModels,
    loadSessions,
    newSession,
    openSession,
    deleteSession,
    send,
    stop
  }
})
