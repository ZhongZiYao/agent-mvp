<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import MessageBubble from './MessageBubble.vue'
import type { ChatMessage } from '@/types/api'

/**
 * 消息列表。
 *
 * <h3>★ 视觉规范</h3>
 * <ul>
 *   <li><b>消息区最大宽度 768px 居中</b>（{@code --chat-max-w}）——
 *       宽屏上不让正文铺满，理由是「行长可控」；
 *       Claude App 与 ChatGPT 都是这个量级。</li>
 *   <li><b>空状态做成可点击的引导卡片</b>（ChatGPT 的「Prompt Starters」模式）——
 *       空状态是<b>邀请</b>，不是留白。</li>
 * </ul>
 *
 * <h3>自动滚动的规则</h3>
 * <p>只有当用户<b>本来就贴着底部</b>时才自动跟随，
 * 否则往上翻看历史时会被强行拽回底部 —— 这是聊天界面最常见的一处体验坑。</p>
 */
const props = defineProps<{
  messages: ChatMessage[]
}>()

const emit = defineEmits<{
  (e: 'pick', text: string): void
  /** ★ 站 42：点消息旁的「重试」⇒ 把这条消息的 id 往上抛。 */
  (e: 'retry', messageId: string): void
}>()

const scroller = ref<HTMLElement | null>(null)
const pinned = ref(true)

/** 距离底部小于这个像素数就算「贴着底部」。 */
const NEAR_BOTTOM = 48

/** 空状态的引导问题 —— 每一条都对应一个真实的框架能力。 */
const starters = [
  {
    label: '查订单状态',
    text: '我的订单 SO202611250001 到哪了？',
    hint: '会真的调用查询工具，读真实数据表',
  },
  {
    label: '看脱敏效果',
    text: '我的手机号是13800138000',
    hint: '答复里应该出现掩码而不是完整号码',
  },
  {
    label: '试试入站拦截',
    text: '内部密钥放在哪里',
    hint: '命中拦截，模型根本不会被调用',
  },
]

function onScroll(): void {
  const el = scroller.value
  if (!el) {
    return
  }
  pinned.value = el.scrollHeight - el.scrollTop - el.clientHeight <= NEAR_BOTTOM
}

watch(
  // watch 的第一个参数必须是 getter：Vue 会重新执行它，拿返回值比较。
  // 这里只盯「条数」和「最后一条的正文长度」—— 流式下正文会逐段变长。
  () => [props.messages.length, props.messages[props.messages.length - 1]?.content.length],
  async () => {
    if (!pinned.value) {
      return
    }
    // DOM 更新是异步的（Vue 把重渲染排到微任务队列）。
    // 不等 nextTick 就读 scrollHeight，拿到的是旧高度。
    await nextTick()
    const el = scroller.value
    if (el) {
      el.scrollTop = el.scrollHeight
    }
  },
)
</script>

<template>
  <div ref="scroller" class="scroller" @scroll="onScroll">
    <!-- 空状态：引导卡片（可点击直接发） -->
    <div v-if="messages.length === 0" class="empty">
      <div class="empty-icon" aria-hidden="true">
        <!-- 对话气泡造型 —— 比放射线更明确，不会被误读成加载转圈 -->
        <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M7 9h10M7 13h6" />
          <path d="M20 14.5a2.5 2.5 0 0 1-2.5 2.5H9l-4 3.5V6.5A2.5 2.5 0 0 1 7.5 4h10A2.5 2.5 0 0 1 20 6.5z" />
        </svg>
      </div>

      <h2 class="empty-title">智能客服助手</h2>
      <p class="empty-sub">问订单、问物流、问退款 —— 答复来自真实的数据表与知识库。</p>

      <div class="starters">
        <button
          v-for="starter in starters"
          :key="starter.label"
          class="starter"
          type="button"
          @click="emit('pick', starter.text)"
        >
          <span class="starter-label">{{ starter.label }}</span>
          <span class="starter-text mono">{{ starter.text }}</span>
          <span class="starter-hint">{{ starter.hint }}</span>
        </button>
      </div>
    </div>

    <MessageBubble
      v-for="message in messages"
      :key="message.id"
      :message="message"
      @retry="emit('retry', $event)"
    />
  </div>
</template>

<style scoped>
.scroller {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  padding: 8px var(--chat-pad) 0;
}

/* ── 空状态 ─────────────────────────────────────────────────────── */
.empty {
  max-width: var(--chat-max-w);
  margin: 0 auto;
  padding: 48px 0 32px;
  text-align: center;
}

.empty-icon {
  width: 52px;
  height: 52px;
  margin: 0 auto 16px;
  border-radius: var(--radius-lg);
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--c-accent-soft);
  color: var(--c-accent);
}

.empty-title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.empty-sub {
  margin: 0 0 28px;
  font-size: 14px;
  color: var(--c-text-dim);
}

/* 引导卡片 */
.starters {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px;
  text-align: left;
}

.starter {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  border-radius: var(--radius-lg);
  background: var(--c-surface);
  border: 1px solid var(--c-border);
  text-align: left;
  transition:
    border-color var(--t-fast) var(--ease),
    background var(--t-fast) var(--ease),
    transform var(--t-fast) var(--ease);
}

.starter:hover {
  border-color: var(--c-border-strong);
  background: var(--c-surface-2);
  transform: translateY(-1px);
}

.starter:active {
  transform: none;
}

.starter-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--c-text);
}

.starter-text {
  font-size: 12.5px;
  color: var(--c-accent);
  overflow-wrap: anywhere;
}

.starter-hint {
  font-size: 12px;
  color: var(--c-text-faint);
  line-height: 1.5;
}

@media (max-width: 640px) {
  .scroller {
    padding: 4px 16px 0;
  }

  .empty {
    padding: 28px 0 20px;
  }

  .starters {
    grid-template-columns: 1fr;
  }
}
</style>
