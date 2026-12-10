<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { modelKey, useChatStore } from '../stores/chat'
import { useTheme } from '../theme'
import MessageItem from './MessageItem.vue'
import SessionSidebar from './SessionSidebar.vue'

const store = useChatStore()
const { dark, toggleTheme } = useTheme()
const prompt = ref('')
const scroller = ref<HTMLElement | null>(null)

onMounted(() => {
  store.loadModels()
  store.loadSessions()
})

watch(
  () =>
    store.messages
      .map((message) => `${message.content.length}:${message.steps.map((step) => step.reasoning.length).join(',')}`)
      .join('|'),
  async () => {
    await nextTick()
    if (scroller.value) {
      scroller.value.scrollTop = scroller.value.scrollHeight
    }
  }
)

async function onSend(): Promise<void> {
  const text = prompt.value.trim()
  if (!text || store.running) {
    return
  }
  prompt.value = ''
  await store.send(text)
}
</script>

<template>
  <div class="flex h-dvh bg-content text-primary">
    <SessionSidebar />

    <main class="flex min-w-0 flex-1 flex-col">
      <div ref="scroller" class="flex-1 overflow-y-auto">
        <div class="sticky top-3 z-20 mx-4 mt-3">
          <header class="glass glass-sweep flex items-center justify-between rounded-full px-5 py-2">
            <span class="text-[15px] font-semibold">AI Agent</span>
            <button
              type="button"
              class="glass glass-sweep rounded-full px-3 py-1 text-xs font-medium transition active:scale-95"
              @click="toggleTheme"
            >
              {{ dark ? '浅色外观' : '深色外观' }}
            </button>
          </header>
        </div>

        <div class="flex w-full flex-col gap-4 px-6 pt-4 pb-6">
          <el-alert v-if="store.loadError" :title="store.loadError" type="error" show-icon :closable="false" />
          <el-alert
            v-else-if="!store.models.length"
            title="后端未返回可用模型，请检查模型配置"
            type="warning"
            show-icon
            :closable="false"
          />
          <el-empty v-if="!store.messages.length" description="输入提示词开始对话" />
          <MessageItem v-for="message in store.messages" :key="message.id" :message="message" />
        </div>
      </div>

      <div class="shrink-0 px-6 pt-2 pb-4">
        <div class="composer-card rounded-3xl px-2 pt-1 pb-2">
          <el-input
            v-model="prompt"
            class="composer-input"
            type="textarea"
            :rows="2"
            placeholder="输入提示词，Ctrl + Enter 发送"
            @keydown.ctrl.enter="onSend"
          />

          <div class="flex items-center justify-between gap-2 px-1">
            <el-select
              v-model="store.selected"
              class="glass glass-select w-48 rounded-full"
              placeholder="选择模型"
            >
              <el-option
                v-for="model in store.models"
                :key="modelKey(model)"
                :label="`${model.providerDisplayName} · ${model.displayName}`"
                :value="modelKey(model)"
              />
            </el-select>

            <button
              v-if="store.running"
              type="button"
              class="glass glass-accent glass-sweep shrink-0 rounded-full px-4 py-1 text-sm font-medium whitespace-nowrap transition active:scale-95"
              @click="store.stop()"
            >
              停止
            </button>
            <button
              v-else
              type="button"
              class="glass glass-accent glass-sweep shrink-0 rounded-full px-4 py-1 text-sm font-medium whitespace-nowrap transition active:scale-95 disabled:opacity-40"
              :disabled="!prompt.trim() || !store.selected"
              @click="onSend"
            >
              发送
            </button>
          </div>
        </div>
      </div>
    </main>
  </div>
</template>
