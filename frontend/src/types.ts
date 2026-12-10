export interface ModelDescriptor {
  provider: string
  providerDisplayName: string
  model: string
  displayName: string
  supportsTools: boolean
  supportsStream: boolean
}

export interface ToolCall {
  id: string
  name: string
  arguments: string
}

export interface ToolInvocation extends ToolCall {
  output: string
  success: boolean
  durationMs: number
}

export interface AgentStep {
  iteration: number
  thought: string
  toolCalls: ToolInvocation[]
}

export interface AgentResult {
  sessionId: string
  answer: string
  steps: AgentStep[]
  iterations: number
  reachedLimit: boolean
}

export type AgentEventType = 'ITERATION' | 'TOKEN' | 'REASONING' | 'TOOL_CALL' | 'TOOL_RESULT' | 'DONE' | 'ERROR'

export interface AgentEvent {
  type: AgentEventType
  data: Record<string, any>
}

export interface SessionSummary {
  sessionId: string
  title: string
  messageCount: number
  updatedAt: string
}

export interface HistoryMessage {
  role: 'SYSTEM' | 'USER' | 'ASSISTANT' | 'TOOL'
  content: string | null
  reasoning: string | null
  toolCalls: ToolCall[]
  toolCallId: string | null
  name: string | null
}

export interface SessionDetail {
  sessionId: string
  messages: HistoryMessage[]
}
