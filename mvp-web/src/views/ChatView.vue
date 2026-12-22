<script setup lang="ts">
import { computed } from 'vue'
import ChatInput from '@/components/ChatInput.vue'
import MessageList from '@/components/MessageList.vue'
import { useChatStore } from '@/store/chat'

/**
 * 聊天主视图 —— <b>只做转发</b>。
 *
 * <p>改造前这里还有一整套 WS 建连时机的处理（{@code watch(auth.token)} + {@code immediate} +
 * {@code onMounted} 三重保险）。同步一条路之后没有连接要建，全删。</p>
 */
const chat = useChatStore()

/**
 * ★ 站 75：输入框内容 = <b>当前会话的草稿</b>。
 *
 * <p>会话一切换，这个 computed 就自动换成那个会话的草稿 ——
 * 没写过草稿的会话是空框，写过没发的会话切回来还在原处。</p>
 */
const draft = computed({
  get: () => chat.draftFor(chat.sessionId),
  set: (value: string) => chat.setDraft(chat.sessionId, value),
})

function onSend(text: string): void {
  // void：显式声明「我知道它返回 Promise，但我故意不等」。
  // send 内部自己 catch 了错误并落到气泡上，这里不需要再处理。
  void chat.send(text)
}

/**
 * ★ 站 42：点消息旁的「重试」⇒ 把那条消息重新发一次。
 *
 * <p>场景：另开一个会话发消息时，上一轮还在生成 ⇒ 后端拒绝（11003）
 * ⇒ 那条消息上出现「提示 + 重试」⇒ 那一轮结束后点一下即可再发。</p>
 */
function onRetry(messageId: string): void {
  void chat.retry(messageId)
}
</script>

<template>
  <div class="view">
    <!-- 错误提示条：贴在顶部，不打断对话流 -->
    <div v-if="chat.hint" class="hint" role="status">
      <span class="hint-dot" aria-hidden="true"></span>
      {{ chat.hint }}
    </div>

    <MessageList :messages="chat.messages" @pick="onSend" @retry="onRetry" />

    <ChatInput v-model="draft" :disabled="chat.sending" @send="onSend" />
  </div>
</template>

<style scoped>
.view {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
  background: var(--c-bg);
}

.hint {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: var(--chat-max-w);
  width: 100%;
  margin: 8px auto 0;
  padding: 8px 14px;
  font-size: 12.5px;
  background: var(--c-danger-soft);
  color: var(--c-danger);
  border-radius: var(--radius);
}

.hint-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  flex: 0 0 auto;
}
</style>
