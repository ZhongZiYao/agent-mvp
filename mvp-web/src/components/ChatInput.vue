<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import AppIcon from './AppIcon.vue'

/**
 * 输入框（composer）。
 *
 * <h3>★ 视觉规范（按 ChatGPT / Claude 的实际做法重构）</h3>
 * <ol>
 *   <li><b>圆角容器 + 内嵌发送按钮</b>：按钮绝对定位在右下角，
 *       输入文字时留出右侧空间（{@code padding-right}）——
 *       「一个按钮两个状态」是这类输入框的核心手法。</li>
 *   <li><b>高度自适应</b>：min 56px / max 200px，随内容增长 ——
 *       超过就内部滚动。</li>
 *   <li><b>焦点时轻微上浮</b>（边框变主色 + 柔和阴影），
 *       而不是变色 —— 保证动效在 120–200ms 区间内。</li>
 * </ol>
 *
 * <h3>保留的两条纪律</h3>
 * <ul>
 *   <li><b>Enter 发送 / Shift+Enter 换行</b>；</li>
 *   <li><b>中文输入法组字中，Enter 是「选词」不是「发送」</b>
 *       （{@code compositionstart} / {@code compositionend}）——
 *       少了这一条，中文用户每次选词都会误发一条空消息。</li>
 * </ul>
 *
 * <p><b>⚠️ 不做「停止生成」按钮</b>：后端没有提供取消流式的接口
 * （{@code AbortController} 只在浏览器侧断开，服务端的模型调用仍会跑完）。
 * 画一个点了没用的按钮不如不画。</p>
 */
const props = defineProps<{
  disabled?: boolean
  placeholder?: string
  /**
   * ★ 站 75：输入框的文本<b>由外部持有</b>（父组件绑会话草稿）。
   *
   * <p>为什么不再用组件本地的 ref：本地状态<b>不认会话</b> ——
   * 切到另一个会话时组件并不重建，那份草稿就跟着过去了
   * ⇒ 轻则内容串台，重则把 A 会话的草稿发到 B 会话。</p>
   */
  modelValue?: string
}>()

const emit = defineEmits<{
  (e: 'send', text: string): void
  (e: 'update:modelValue', value: string): void
}>()

/** 输入框文本：读写都走 v-model ⇒ 内容归父组件（会话草稿）所有。 */
const text = computed({
  get: () => props.modelValue ?? '',
  set: (value: string) => emit('update:modelValue', value),
})
/** 中文输入法组字中。 */
const composing = ref(false)
/** 输入框是否有焦点（用于边框/阴影的状态反馈）。 */
const focused = ref(false)
const textareaRef = ref<HTMLTextAreaElement | null>(null)

/** 有内容 ⇒ 显示发送箭头；无内容 ⇒ 显示提示图标（「空输入时按钮是另一种功能」的设计手法）。 */
const hasText = computed(() => text.value.trim().length > 0)

/**
 * 输入框高度自适应。
 *
 * <p>先归零高度再读 scrollHeight —— 这是 textarea 自适应高度的通用做法：
 * 直接读会把上一次撑开的高度算进去。</p>
 */
function autoGrow(): void {
  const el = textareaRef.value
  if (!el) {
    return
  }
  el.style.height = 'auto'
  el.style.height = `${el.scrollHeight}px`
}

watch(text, () => {
  void nextTick(autoGrow)
})

function submit(): void {
  if (props.disabled) {
    return
  }
  const value = text.value.trim()
  if (!value) {
    return
  }
  emit('send', value)
  text.value = ''
  void nextTick(() => {
    autoGrow()
    textareaRef.value?.focus()
  })
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter' || event.shiftKey) {
    return
  }
  // 组字中：Enter 是「选词」，不是「发送」
  if (composing.value || event.isComposing) {
    return
  }
  event.preventDefault()
  submit()
}
</script>

<template>
  <div class="composer">
    <div class="shell" :class="{ 'shell-focus': focused }">
      <textarea
        ref="textareaRef"
        v-model="text"
        class="input"
        rows="1"
        :placeholder="placeholder ?? '说点什么…'"
        :disabled="disabled"
        @keydown="onKeydown"
        @compositionstart="composing = true"
        @compositionend="composing = false"
        @focus="focused = true"
        @blur="focused = false"
      ></textarea>

      <!-- 发送按钮：绝对定位在右下角 -->
      <button
        class="send"
        type="button"
        :class="{ 'send-active': hasText }"
        :disabled="disabled || !hasText"
        :title="hasText ? '发送' : '输入内容后可发送'"
        aria-label="发送"
        @click="submit"
      >
        <AppIcon :name="hasText ? 'send' : 'info'" :size="16" />
      </button>
    </div>

    <!-- 快捷键提示：极淡，不抢注意力 -->
    <p class="hint mono">Enter 发送 · Shift+Enter 换行</p>
  </div>
</template>

<style scoped>
.composer {
  flex: 0 0 auto;
  padding: 12px var(--chat-pad) 16px;
  background: var(--c-bg);
  /* 顶部一条分隔线 —— 让输入区与消息区有「层」的区分。
     不是靠一条硬边框（ChatGPT 的做法是纯留白 + 输入框自身有边框）。 */
  border-top: 1px solid var(--c-border);
}

/* 圆角容器 —— 「这是一个聚焦的字段」 */
.shell {
  position: relative;
  max-width: var(--chat-max-w);
  margin: 0 auto;
  background: var(--c-surface);
  border: 1px solid var(--c-border-strong);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
  transition:
    border-color var(--t-fast) var(--ease),
    box-shadow var(--t-fast) var(--ease);
}

.shell-focus {
  border-color: var(--c-accent);
  box-shadow: 0 0 0 3px var(--c-accent-soft);
}

.input {
  display: block;
  width: 100%;
  min-height: calc(var(--input-min-h) - 2px);
  max-height: calc(var(--input-max-h) - 2px);
  /* 右侧留出发送按钮的位置 */
  padding: 16px 52px 16px 18px;
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  font-size: 15px;
  line-height: 1.6;
  color: var(--c-text);
  overflow-y: auto;
}

.input::placeholder {
  color: var(--c-text-faint);
}

.input:disabled {
  opacity: 0.6;
}

/* 发送按钮：右下角内嵌 */
.send {
  position: absolute;
  right: 10px;
  bottom: 10px;
  width: 36px;
  height: 36px;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--c-text-faint);
  background: transparent;
  transition:
    background var(--t-fast) var(--ease),
    color var(--t-fast) var(--ease),
    transform var(--t-fast) var(--ease);
}

.send:disabled {
  opacity: 0.5;
}

.send-active {
  background: var(--c-accent);
  color: var(--c-on-accent);
}

.send-active:hover:not(:disabled) {
  background: var(--c-accent-hover);
}

.send-active:active:not(:disabled) {
  transform: scale(0.94);
}

.hint {
  max-width: var(--chat-max-w);
  margin: 6px auto 0;
  font-size: 11px;
  color: var(--c-text-faint);
  text-align: right;
}

@media (max-width: 640px) {
  .composer {
    padding: 10px 16px calc(12px + env(safe-area-inset-bottom));
  }

  /* 移动端输入框字号必须 ≥16px，否则 iOS Safari 会自动放大页面 */
  .input {
    font-size: 16px;
  }

  /* 触控目标 44px（Apple HIG / Material 最小标准） */
  .send {
    width: 44px;
    height: 44px;
    right: 8px;
    bottom: 8px;
  }
}
</style>
