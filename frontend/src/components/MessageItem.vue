<script setup lang="ts">
import { computed } from 'vue'
import type { ChatMessageView } from '../stores/chat'

const props = defineProps<{ message: ChatMessageView }>()

const hasReasoning = computed(() => props.message.steps.some((step) => step.reasoning))
</script>

<template>
  <div class="flex flex-col gap-1" :class="message.role === 'user' ? 'items-end' : 'items-start'">
    <div class="px-1 text-xs text-tertiary">{{ message.role === 'user' ? '我' : 'Agent' }}</div>

    <div
      class="max-w-[80%] rounded-3xl px-4 py-3"
      :class="message.role === 'user' ? 'bg-accent text-white' : 'border border-separator bg-card text-primary'"
    >
      <div v-if="message.content" class="text-[15px] leading-relaxed whitespace-pre-wrap break-words">
        {{ message.content }}
      </div>
      <div v-else-if="message.loading && !hasReasoning" class="text-sm text-secondary">思考中...</div>

      <div v-for="step in message.steps" :key="step.iteration" class="mt-3 border-t border-separator pt-2.5">
        <div class="mb-1.5 text-xs font-semibold text-secondary">第 {{ step.iteration }} 轮</div>

        <details
          v-if="step.reasoning"
          class="mb-2 rounded-2xl bg-content px-3 py-2 text-xs text-secondary"
          :open="message.loading"
        >
          <summary class="cursor-pointer font-semibold">思考过程</summary>
          <div class="mt-1.5 whitespace-pre-wrap break-words">{{ step.reasoning }}</div>
        </details>

        <div v-for="call in step.toolCalls" :key="call.id" class="mb-1.5 rounded-2xl bg-content px-3 py-2 text-xs">
          <div class="flex items-center gap-2">
            <el-tag size="small" :type="call.pending ? 'info' : call.success ? 'success' : 'danger'">
              {{ call.pending ? '调用中' : call.success ? '成功' : '失败' }}
            </el-tag>
            <span class="font-mono text-primary">{{ call.name }}</span>
            <span v-if="!call.pending" class="text-tertiary">{{ call.durationMs }} ms</span>
          </div>
          <div class="mt-1 font-mono break-all text-secondary">入参：{{ call.arguments }}</div>
          <div v-if="!call.pending" class="mt-0.5 font-mono break-all text-secondary">结果：{{ call.output }}</div>
        </div>
      </div>

      <el-alert
        v-if="message.error"
        class="mt-3"
        :title="message.error"
        type="error"
        show-icon
        :closable="false"
      />
      <el-alert
        v-if="message.reachedLimit"
        class="mt-3"
        title="已达到最大轮次，答案可能不完整"
        type="warning"
        show-icon
        :closable="false"
      />
    </div>
  </div>
</template>
