import type { AgentEvent, AgentResult, ModelDescriptor, SessionDetail, SessionSummary } from '../types'

const BASE = '/api'

export interface ChatPayload {
  provider: string
  model: string
  prompt: string
  sessionId?: string
  maxIterations?: number
}

export async function fetchModels(): Promise<ModelDescriptor[]> {
  const response = await fetch(`${BASE}/models`)
  if (!response.ok) {
    throw new Error(await readError(response))
  }
  return response.json()
}

export async function chat(payload: ChatPayload): Promise<AgentResult> {
  const response = await fetch(`${BASE}/agent/chat`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload)
  })
  if (!response.ok) {
    throw new Error(await readError(response))
  }
  return response.json()
}

export async function streamChat(
  payload: ChatPayload,
  onEvent: (event: AgentEvent) => void,
  signal?: AbortSignal
): Promise<void> {
  const response = await fetch(`${BASE}/agent/chat/stream`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
    signal
  })
  if (!response.ok || !response.body) {
    throw new Error(await readError(response))
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) {
      break
    }
    buffer += decoder.decode(value, { stream: true })
    const frames = buffer.split('\n\n')
    buffer = frames.pop() ?? ''
    for (const frame of frames) {
      for (const line of frame.split('\n')) {
        if (!line.startsWith('data:')) {
          continue
        }
        const raw = line.slice(5).trim()
        if (raw) {
          onEvent(JSON.parse(raw) as AgentEvent)
        }
      }
    }
  }
}

export async function fetchSessions(): Promise<SessionSummary[]> {
  const response = await fetch(`${BASE}/agent/sessions`)
  if (!response.ok) {
    throw new Error(await readError(response))
  }
  return response.json()
}

export async function fetchSession(sessionId: string): Promise<SessionDetail> {
  const response = await fetch(`${BASE}/agent/sessions/${encodeURIComponent(sessionId)}`)
  if (!response.ok) {
    throw new Error(await readError(response))
  }
  return response.json()
}

export async function clearSession(sessionId: string): Promise<void> {
  await fetch(`${BASE}/agent/sessions/${encodeURIComponent(sessionId)}`, { method: 'DELETE' })
}

async function readError(response: Response): Promise<string> {
  try {
    const body = await response.json()
    return body.message ?? `请求失败 (${response.status})`
  } catch {
    return `请求失败 (${response.status})`
  }
}
