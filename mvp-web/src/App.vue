<script setup lang="ts">
import ChatView from '@/views/ChatView.vue'
import { useChatStore } from '@/store/chat'

/**
 * 应用外壳 —— <b>单栏</b>。
 *
 * <p>改造前这里是两栏（对话 + 装配面板）加一个移动端抽屉，
 * 面板的数据来自 {@code GET /api/agent/assembly}。
 * 装配快照那个端点后端仍然保留（直接 curl 就能看），前端不再为它单开一栏。
 */
const chat = useChatStore()
</script>

<template>
  <div class="shell">
    <header class="topbar">
      <div class="brand">
        <span class="brand-mark" aria-hidden="true"></span>
        <h1>agent-mvp · 客服 H5</h1>
      </div>

      <div class="topbar-right">
        <span class="chip">
          会话 <span class="mono">{{ chat.sessionId }}</span>
        </span>
        <button class="btn btn-ghost" type="button" @click="chat.clear()">
          清空
        </button>
      </div>
    </header>

    <main class="body">
      <ChatView />
    </main>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap);
  padding: 10px 16px;
  background: var(--c-surface);
  border-bottom: 1px solid var(--c-border);
  flex: 0 0 auto;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.brand-mark {
  width: 10px;
  height: 10px;
  border-radius: 3px;
  background: var(--c-primary);
  flex: 0 0 auto;
}

.brand h1 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
}

.chip {
  font-size: 12px;
  color: var(--c-text-dim);
  background: var(--c-surface-2);
  border: 1px solid var(--c-border);
  border-radius: 999px;
  padding: 3px 10px;
  white-space: nowrap;
}

.body {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
</style>
