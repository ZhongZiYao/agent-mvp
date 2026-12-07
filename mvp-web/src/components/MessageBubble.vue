<script setup lang="ts">
import { computed } from 'vue'
import type { ChatMessage } from '@/types/api'

/**
 * 消息气泡 —— <b>纯渲染</b>。
 *
 * <p>改造前气泡上挂着三种「事实标记」（受理号 / 幂等命中 / 重发次数）和一个重发按钮，
 * 全部来自被砍掉的接入层机制。现在只剩正文 + 一个状态文案。
 */
const props = defineProps<{
  message: ChatMessage
}>()

const isUser = computed(() => props.message.role === 'user')

/** 状态 → 文案。 */
const statusText = computed(() => {
  switch (props.message.status) {
    case 'pending':
      return '生成中…'
    case 'streaming':
      // ⚠️ 站 6 新增：流式打字过程中。少了这一支，
      //    打字期间状态栏会空白 —— 用户看不出「还在生成」。
      return '正在接收…'
    case 'done':
      return '已完成'
    case 'error':
      return '出错'
    default:
      return ''
  }
})
</script>

<template>
  <div class="row" :class="isUser ? 'row-user' : 'row-assistant'">
    <div class="bubble" :class="isUser ? 'bubble-user' : 'bubble-assistant'">
      <p class="text">{{ message.content }}</p>
    </div>

    <div v-if="!isUser" class="status mono">{{ statusText }}</div>
  </div>
</template>

<style scoped>
.row {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 14px;
}

.row-user {
  flex-direction: row-reverse;
}

.bubble {
  max-width: min(78%, 560px);
  padding: 9px 12px;
  border-radius: var(--radius-lg);
  position: relative;
}

.bubble-user {
  background: var(--c-primary);
  color: #fff;
  border-bottom-right-radius: 4px;
}

.bubble-assistant {
  background: var(--c-surface);
  border: 1px solid var(--c-border);
  border-bottom-left-radius: 4px;
}

.text {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.status {
  flex: 0 0 auto;
  font-size: 11px;
  color: var(--c-text-faint);
  padding-top: 3px;
}

@media (max-width: 640px) {
  .bubble {
    max-width: 86%;
  }
}
</style>
