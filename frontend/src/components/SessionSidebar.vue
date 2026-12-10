<script setup lang="ts">
import { useChatStore } from '../stores/chat'

const store = useChatStore()

function formatTime(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  const pad = (input: number): string => String(input).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}
</script>

<template>
  <aside class="flex w-72 shrink-0 flex-col border-r border-separator bg-content">
    <div class="flex items-center justify-between px-4 pt-4 pb-2">
      <span class="text-sm font-semibold text-secondary">会话历史</span>
      <button
        type="button"
        class="glass glass-sweep rounded-full px-3.5 py-1.5 text-sm font-medium transition active:scale-95 disabled:opacity-40"
        :disabled="store.running"
        @click="store.newSession()"
      >
        新建
      </button>
    </div>

    <div class="flex-1 overflow-y-auto px-3 pb-4">
      <el-empty v-if="!store.sessions.length" description="暂无会话" :image-size="60" />
      <div
        v-for="session in store.sessions"
        :key="session.sessionId"
        class="mb-2 cursor-pointer rounded-2xl px-3 py-2.5 transition hover:bg-elevated"
        :class="session.sessionId === store.activeSessionId ? 'bg-selected' : 'bg-card'"
        @click="store.openSession(session.sessionId)"
      >
        <div class="truncate text-sm text-primary">{{ session.title }}</div>
        <div class="mt-1 flex items-center justify-between text-xs text-tertiary">
          <span>{{ formatTime(session.updatedAt) }}</span>
          <button
            type="button"
            class="transition hover:text-accent active:scale-95"
            @click.stop="store.deleteSession(session.sessionId)"
          >
            删除
          </button>
        </div>
      </div>
    </div>
  </aside>
</template>
