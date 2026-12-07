<script setup lang="ts">
import { onMounted, ref } from 'vue'
import ChatView from '@/views/ChatView.vue'
import AppIcon from '@/components/AppIcon.vue'
import { useChatStore } from '@/store/chat'

/**
 * 应用外壳 —— <b>侧栏 + 主对话区</b>。
 *
 * <h3>★ 布局规格（按 Claude App / ChatGPT 实际布局重构）</h3>
 * <pre>
 *   桌面（≥ 1024px）：
 *   ┌──────────┬────────────────────────────────────┐
 *   │ 侧边栏   │  顶栏（56px）                       │
 *   │ 260px    │  ┌──────────────────────────────┐  │
 *   │          │  │ 消息区（max 768px 居中）     │  │
 *   │ 本会话   │  │                              │  │
 *   │ 装配快照 │  │                              │  │
 *   │          │  └──────────────────────────────┘  │
 *   │          │  输入区（粘底，圆角容器）           │
 *   └──────────┴────────────────────────────────────┘
 * </pre>
 *
 * <h3>⚠️ 侧栏里放什么（以及为什么不放什么）</h3>
 * <p><b>放</b>：本次会话的真实信息（会话号、消息数、状态存储实现）、后端装配快照
 * （{@code GET /api/assembly} 真实返回的数据）。</p>
 * <p><b>不放</b>：<b>会话列表</b>。后端没有 threads API（每次 {@code clear()} 就是全新会话），
 * 画一个会话列表是<b>假控件</b> —— 点进去是空的。
 * <b>「有就画、没有就不画」是这条界面纪律的核心。</b></p>
 *
 * <p>改造前这里也是两栏，但右栏是「装配面板」且移动端用抽屉；
 * 现在侧栏承载「会话信息 + 装配快照」，移动端仍是抽屉但宽度按 Claude 规格
 * （{@code min(80vw, 280px)}）。</p>
 */
const chat = useChatStore()

/** 移动端侧栏是否展开。 */
const sidebarOpen = ref(false)

/** 装配快照 —— 来自后端真实接口。 */
const assembly = ref<Record<string, unknown> | null>(null)
const assemblyError = ref('')

async function loadAssembly(): Promise<void> {
  try {
    const response = await fetch('/api/assembly')
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}`)
    }
    assembly.value = (await response.json()) as Record<string, unknown>
  } catch (e) {
    assemblyError.value = e instanceof Error ? e.message : String(e)
  }
}

onMounted(() => {
  void loadAssembly()
})

/** 侧栏里的若干关键字段（后端快照里真实存在的键）。 */
function assemblyValue(key: string): string {
  const value = assembly.value?.[key]
  return value === undefined || value === null ? '—' : String(value)
}
</script>

<template>
  <div class="shell">
    <!-- ── 侧边栏 ────────────────────────────────────────────────── -->
    <aside class="sidebar" :class="{ open: sidebarOpen }">
      <div class="sidebar-head">
        <div class="brand">
          <span class="brand-mark" aria-hidden="true"></span>
          <span class="brand-name">智能客服</span>
        </div>
        <button
          class="btn btn-ghost btn-icon sidebar-close"
          type="button"
          aria-label="关闭侧栏"
          @click="sidebarOpen = false"
        >
          <AppIcon name="menu" :size="18" />
        </button>
      </div>

      <!-- 本次会话：真实信息 -->
      <section class="panel">
        <h2 class="panel-title">当前会话</h2>
        <dl class="kv">
          <dt>会话号</dt>
          <dd class="mono">{{ chat.sessionId }}</dd>
          <dt>消息数</dt>
          <dd>{{ chat.messages.length }}</dd>
          <dt>状态</dt>
          <dd>
            <span class="dot" :class="{ 'dot-live': chat.sending }"></span>
            {{ chat.sending ? '生成中' : '空闲' }}
          </dd>
        </dl>
        <button class="btn btn-ghost clear-btn" type="button" @click="chat.clear()">
          <AppIcon name="trash" :size="14" />
          新建会话
        </button>
      </section>

      <!-- 装配快照：来自后端真实接口 -->
      <section class="panel">
        <h2 class="panel-title">Agent 装配快照</h2>
        <p v-if="assemblyError" class="panel-error">{{ assemblyError }}</p>
        <dl v-else-if="assembly" class="kv">
          <dt>Agent</dt>
          <dd class="mono">{{ assemblyValue('agentName') }}</dd>
          <dt>模型</dt>
          <dd class="mono">{{ assemblyValue('model') }}</dd>
          <dt>状态存储</dt>
          <dd class="mono">{{ assemblyValue('stateStore') }}</dd>
          <dt>迭代上限</dt>
          <dd>{{ assemblyValue('maxIters') }}</dd>
          <dt>治理中间件</dt>
          <dd>{{ (assembly.middlewares as string[] | undefined)?.length ?? 0 }} 个</dd>
        </dl>
        <p v-else class="panel-loading">加载中…</p>
      </section>

      <p class="sidebar-foot">
        端点 <code class="mono">GET /api/assembly</code> ·
        <a href="/api/assembly" target="_blank" rel="noreferrer">原始 JSON</a>
      </p>
    </aside>

    <!-- 移动端抽屉的遮罩 -->
    <div
      v-if="sidebarOpen"
      class="scrim"
      @click="sidebarOpen = false"
    ></div>

    <!-- ── 主区 ──────────────────────────────────────────────────── -->
    <div class="main">
      <header class="topbar">
        <button
          class="btn btn-ghost btn-icon menu-btn"
          type="button"
          aria-label="打开侧栏"
          @click="sidebarOpen = true"
        >
          <AppIcon name="menu" :size="18" />
        </button>

        <div class="topbar-title">
          <span class="topbar-name">智能客服助手</span>
          <span class="topbar-sub mono">MvpCustomerServiceAgent</span>
        </div>

        <div class="topbar-right">
          <span class="chip mono">{{ chat.sessionId }}</span>
          <button class="btn btn-ghost btn-icon" type="button" title="新建会话" @click="chat.clear()">
            <AppIcon name="trash" :size="16" />
          </button>
        </div>
      </header>

      <main class="body">
        <ChatView />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  display: flex;
  height: 100%;
  overflow: hidden;
}

/* ── 侧边栏：260px（Claude 规格）─────────────────────────────────── */
.sidebar {
  width: var(--sidebar-w);
  flex: 0 0 var(--sidebar-w);
  display: flex;
  flex-direction: column;
  background: var(--c-surface-2);
  border-right: 1px solid var(--c-border);
  overflow-y: auto;
}

.sidebar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: var(--header-h);
  padding: 0 12px 0 16px;
  flex: 0 0 auto;
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.brand-mark {
  width: 9px;
  height: 9px;
  border-radius: 3px;
  background: var(--c-accent);
  flex: 0 0 auto;
}

.brand-name {
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.01em;
  white-space: nowrap;
}

.sidebar-close {
  display: none;
}

/* 面板 */
.panel {
  padding: 12px 16px;
  border-top: 1px solid var(--c-border);
}

.panel-title {
  margin: 0 0 10px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  color: var(--c-text-faint);
}

.kv {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 6px 12px;
  margin: 0;
  font-size: 12.5px;
}

.kv dt {
  color: var(--c-text-faint);
  white-space: nowrap;
}

.kv dd {
  margin: 0;
  color: var(--c-text);
  overflow-wrap: anywhere;
  display: flex;
  align-items: center;
  gap: 6px;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--c-text-faint);
  flex: 0 0 auto;
}

.dot-live {
  background: var(--c-accent);
  animation: dot-bounce 1.4s ease-in-out infinite;
}

.clear-btn {
  margin-top: 12px;
  width: 100%;
  justify-content: center;
  border: 1px solid var(--c-border-strong);
  background: var(--c-surface);
}

.panel-error {
  margin: 0;
  font-size: 12px;
  color: var(--c-danger);
}

.panel-loading {
  margin: 0;
  font-size: 12px;
  color: var(--c-text-faint);
}

.sidebar-foot {
  margin-top: auto;
  padding: 12px 16px;
  font-size: 11px;
  color: var(--c-text-faint);
  border-top: 1px solid var(--c-border);
}

.sidebar-foot code {
  font-size: 11px;
}

/* ── 主区 ────────────────────────────────────────────────────────── */
.main {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  display: flex;
  align-items: center;
  gap: 12px;
  height: var(--header-h);
  flex: 0 0 auto;
  padding: 0 var(--chat-pad);
  background: var(--c-bg);
}

.menu-btn {
  display: none;
}

.topbar-title {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.topbar-name {
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.topbar-sub {
  font-size: 11px;
  color: var(--c-text-faint);
}

.topbar-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

.chip {
  font-size: 11.5px;
  color: var(--c-text-dim);
  background: var(--c-surface-2);
  border: 1px solid var(--c-border);
  border-radius: var(--radius-pill);
  padding: 3px 10px;
  white-space: nowrap;
}

.body {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.scrim {
  display: none;
}

/* ── 移动端：侧栏变抽屉（Claude 规格：min(80vw, 280px)）─────────── */
@media (max-width: 1024px) {
  .sidebar {
    position: fixed;
    top: 0;
    left: 0;
    bottom: 0;
    z-index: 1000;
    width: min(80vw, 280px);
    flex-basis: auto;
    transform: translateX(-100%);
    transition: transform 300ms var(--ease);
    box-shadow: var(--shadow-lg);
  }

  .sidebar.open {
    transform: translateX(0);
  }

  .sidebar-close {
    display: inline-flex;
  }

  .scrim {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 999;
    background: rgba(0, 0, 0, 0.35);
  }

  .menu-btn {
    display: inline-flex;
  }

  .topbar {
    padding: 0 16px;
  }

  /* 窄屏隐藏会话号 chip —— 与站 7 的断点纪律一致（实测 320/360/390px 都不溢出） */
  .chip {
    display: none;
  }

  .topbar-sub {
    display: none;
  }
}
</style>
