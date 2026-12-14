<script setup lang="ts">
import { computed, ref } from 'vue'
import AppIcon from './AppIcon.vue'
import MarkdownContent from './MarkdownContent.vue'
import type { ChatMessage } from '@/types/api'

/**
 * 消息气泡 —— <b>纯渲染</b>。
 *
 * <h3>★ 视觉规范（按 Claude App / ChatGPT 实际规格重构）</h3>
 * <p>与改造前最大的三点差异：</p>
 * <ol>
 *   <li><b>AI 消息没有气泡背景</b> —— 文字直接落在页面底色上，只靠排版与留白区分层级。
 *       （Claude 的做法：{@code .message-ai .content} 不设 background）
 *       改造前是「白底 + 边框」，在深色模式下会变成一排方块，视觉噪音大。</li>
 *   <li><b>AI 消息带 32px 头像</b>，用户消息右对齐、无头像。
 *       Claude 用的是 32×32、圆角 8px 的方头像。</li>
 *   <li><b>消息区最大宽度 768px 居中</b>（{@code --chat-max-w}）——
 *       1920px 屏上不铺满，让行长可控。</li>
 * </ol>
 *
 * <h3>★ 站 17：两阶段渲染</h3>
 * <p><b>流式期间用纯文本</b>（打字机逐字出现，格式符号先不管）；
 * <b>结束后</b>再整体渲染成 Markdown（{@link MarkdownContent}）。
 * 理由：流式中间态的 Markdown 必然是半成品（{@code **} 没闭合、表格只出一半），
 * 边流边渲染会一直跳 —— 这是社区的<b>两阶段渲染</b>标准做法。</p>
 *
 * <p><b>⚠️ 流式光标的诚实说明</b>：本站的流式<b>是逐片到达</b>（站 16 改的：
 * 脱敏中间件改成「尾部保持」，不再整块缓冲），
 * 所以光标会像 ChatGPT 那样跟着文字跳动。</p>
 *
 * <p><b>⚠️ 不伪造的能力</b>：后端没有「重新生成」「点赞点踩」「引用来源」的帧，
 * 所以这些按钮<b>不画</b> —— 画了就是点了没反应的假控件。</p>
 */
const props = defineProps<{
  message: ChatMessage
}>()

/**
 * ★ 站 42：点「重试」时把这条消息的 id 抛给上层（store 负责重发）。
 */
const emit = defineEmits<{ (e: 'retry', messageId: string): void }>()

const isUser = computed(() => props.message.role === 'user')
const isStreaming = computed(() => props.message.status === 'streaming')
const isError = computed(() => props.message.status === 'error')

/**
 * ★ 站 17：流式期间不渲染 Markdown（半成品 Markdown 会跳），
 * 结束后才渲染 —— 两阶段。
 */
const useMarkdown = computed(() => !isUser.value && props.message.status !== 'pending' && props.message.status !== 'streaming')

/** 状态 → 文案。 */
const statusText = computed(() => {
  switch (props.message.status) {
    case 'pending':
      return '思考中'
    case 'streaming':
      return '接收中'
    case 'done':
      return ''
    case 'error':
      return '出错'
    default:
      return ''
  }
})

/** 复制按钮的「已复制」反馈态。 */
const copied = ref(false)

async function copyContent(): Promise<void> {
  const text = props.message.content
  if (!text) {
    return
  }
  try {
    await navigator.clipboard.writeText(text)
    copied.value = true
    setTimeout(() => {
      copied.value = false
    }, 1600)
  } catch {
    // 剪贴板不可用（非 HTTPS / 权限拒绝）—— 静默失败，不打断对话
  }
}
</script>

<template>
  <article class="row" :class="isUser ? 'row-user' : 'row-assistant'">
    <!-- AI 头像：32×32、圆角 8px（Claude 规格） -->
    <div v-if="!isUser" class="avatar" aria-hidden="true">
      <!--
        用「实心圆角方块 + 一个简单的对勾/机器人形」不如纯色块来得干净。
        这里选一个【实心圆点阵】造型：比放射线更像标识，不会被误读成加载转圈。
      -->
      <span class="avatar-dot"></span>
      <span class="avatar-dot"></span>
      <span class="avatar-dot"></span>
      <span class="avatar-dot"></span>
    </div>

    <div class="content-wrap">
      <!-- 用户消息：有底色的气泡；AI 消息：无底色，文字直接落在页面上 -->
      <div class="bubble" :class="isUser ? 'bubble-user' : 'bubble-assistant'">
        <!-- ★ 站 17 两阶段：流式期间纯文本（打字机），结束后渲染 Markdown -->
        <p v-if="!useMarkdown" class="text">
          {{ message.content }}
          <!-- 流式光标：只在 streaming 状态出现 -->
          <span v-if="isStreaming" class="caret" aria-hidden="true"></span>
        </p>
        <MarkdownContent v-else :text="message.content" />
      </div>

      <!-- ★ 站 42：被拒绝的那条消息下方给「提示 + 重试」入口（业界的同款交互） -->
      <div v-if="message.retryable" class="retry-row">
        <span class="retry-hint">{{ message.retryHint || '有消息正在生成中，请稍后再试' }}</span>
        <button class="retry-btn" type="button" title="重试这条消息" @click="emit('retry', message.id)">
          <AppIcon name="refresh" :size="13" />
          <span class="meta-text">重试</span>
        </button>
      </div>

      <!-- 元信息行：状态 + 复制（放正文下方，而不是挤在右边） -->
      <div v-if="statusText || (message.content && !isUser)" class="meta">
        <span v-if="statusText" class="status mono" :class="{ 'status-error': isError }">
          {{ statusText }}
        </span>
        <button
          v-if="message.content && !isUser"
          class="meta-btn"
          type="button"
          :title="copied ? '已复制' : '复制'"
          @click="copyContent"
        >
          <AppIcon :name="copied ? 'check' : 'copy'" :size="13" />
          <span v-if="copied" class="meta-text">已复制</span>
        </button>
      </div>
    </div>
  </article>
</template>

<style scoped>
.row {
  display: flex;
  gap: 16px;
  padding: 20px 0;
  animation: fade-up var(--t-base) var(--ease);
}

/* 用户消息右对齐、无头像 */
.row-user {
  flex-direction: row-reverse;
}

.row-user .content-wrap {
  align-items: flex-end;
}

.content-wrap {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

/* AI 头像：32×32、圆角 8px */
.avatar {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  flex-shrink: 0;
  display: grid;
  grid-template-columns: repeat(2, 5px);
  grid-template-rows: repeat(2, 5px);
  place-content: center;
  gap: 3px;
  background: var(--c-accent);
  margin-top: 2px;
}

/* 四点阵列 —— 简洁、不会像加载转圈 */
.avatar-dot {
  width: 5px;
  height: 5px;
  border-radius: 1.5px;
  background: var(--c-on-accent);
  opacity: 0.9;
}

.bubble {
  max-width: 100%;
  min-width: 0;
}

/*
 * 用户消息：底色气泡（Claude 的 .message-user .content）
 * ⚠️ 用 --c-surface-3 而不是更浅的色 —— 浅色主题下 --c-surface-3 是 #f1f2f4，
 *    对比度太低，气泡几乎看不见（实测截图确认过）。
 */
.bubble-user .text {
  background: var(--c-surface-3);
  padding: 12px 16px;
  border-radius: var(--radius-lg);
  font-size: 15px;
  /* 用户气泡右对齐 —— 与 AI 消息形成明确的左右区分 */
  text-align: left;
}

@media (prefers-color-scheme: dark) {
  /* 深色下 --c-surface-3 是 #3a3a3a，对比度够；这里只需确认不与 AI 文字混同 */
  .bubble-user .text {
    background: #3a3a3a;
  }
}

/* AI 消息：无气泡背景 —— 文字直接落在页面底色上 */
.bubble-assistant .text {
  padding: 0;
  font-size: 15px;
  line-height: 1.7;
  color: var(--c-text);
}

.text {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

/* 流式光标 */
.caret {
  display: inline-block;
  width: 2px;
  height: 1em;
  margin-left: 2px;
  vertical-align: text-bottom;
  background: var(--c-accent);
  border-radius: 1px;
  animation: cursor-blink 1s ease-in-out infinite;
}

/* ★ 站 42：重试行（提示 + 重试按钮） */
.retry-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  min-height: 20px;
}

.retry-hint {
  font-size: 12px;
  color: var(--c-text-dim);
}

.retry-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 20px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  font-size: 11px;
  color: var(--c-text-faint);
  transition:
    opacity var(--t-fast) var(--ease),
    background var(--t-fast) var(--ease);
}

.retry-btn:hover {
  background: var(--c-surface-3);
  color: var(--c-text-dim);
}

/* 元信息行 */
.meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  min-height: 20px;
}

.status {
  font-size: 11px;
  color: var(--c-text-faint);
}

.status-error {
  color: var(--c-danger);
}

.meta-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 20px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  font-size: 11px;
  color: var(--c-text-faint);
  opacity: 0;
  transition:
    opacity var(--t-fast) var(--ease),
    background var(--t-fast) var(--ease);
}

/* 悬停时显示 —— 让界面保持克制（框架占比 < 15%） */
.row:hover .meta-btn,
.meta-btn:focus-visible {
  opacity: 1;
}

.meta-btn:hover {
  background: var(--c-surface-3);
  color: var(--c-text-dim);
}

.meta-text {
  font-size: 11px;
}
</style>
