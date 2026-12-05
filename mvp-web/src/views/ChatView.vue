<script setup lang="ts">
import ChatInput from '@/components/ChatInput.vue'
import MessageList from '@/components/MessageList.vue'
import { useChatStore } from '@/store/chat'

/**
 * 聊天主视图 —— <b>只做转发</b>。
 *
 * <p>改造前这里还有一整套 WS 建连时机的处理（{@code watch(auth.token)} + {@code immediate} +
 * {@code onMounted} 三重保险）。同步一条路之后没有连接要建，全删。
 */
const chat = useChatStore()

function onSend(text: string): void {
  // void：显式声明「我知道它返回 Promise，但我故意不等」。
  // send 内部自己 catch 了错误并落到气泡上，这里不需要再处理。
  void chat.send(text)
}
</script>

<template>
  <div class="view">
    <div v-if="chat.hint" class="hint">
      {{ chat.hint }}
    </div>

    <MessageList :messages="chat.messages" />

    <ChatInput :disabled="chat.sending" @send="onSend" />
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
  padding: 7px 16px;
  font-size: 12.5px;
  background: var(--c-warn-soft);
  color: var(--c-warn);
  border-bottom: 1px solid #f0e2c0;
}
</style>
