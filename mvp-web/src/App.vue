<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import ChatView from '@/views/ChatView.vue'
import AuthView from '@/views/AuthView.vue'
import AppIcon from '@/components/AppIcon.vue'
import { useChatStore } from '@/store/chat'
import { useAuthStore } from '@/store/auth'
import { EVENT_UNAUTHORIZED, get } from '@/api/http'
import type { ConversationSummary } from '@/api/conversation'

/**
 * 应用外壳 —— <b>侧栏 + 主对话区</b>。
 *
 * <h3>★ 站 9：登录态门控</h3>
 * <p>三种状态对应三种界面：</p>
 * <ul>
 *   <li><b>校验中</b>（{@code auth.checking}）→ 空白加载态 ——
 *       <b>这段时间不能直接跳登录页</b>，否则每次刷新都要重新登录；</li>
 *   <li><b>未登录</b> → {@code AuthView}；</li>
 *   <li><b>已登录</b> → 主界面。</li>
 * </ul>
 *
 * <p><b>⚠️ 401 的处理集中在这一处</b>：统一 HTTP 层清 token 并派发
 * {@code mvp:unauthorized} 事件，这里监听它、把状态置为未登录。
 * <b>不在各个 store / 组件里各自判断 401</b> ——
 * 那样一定会漏掉某条路径（站 4/站 6 的老坑）。</p>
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
 * <p><b>站 9 更新</b>：会话列表现在有真实数据了（{@code cs_message} 表 + 游标翻页），
 * 但<b>本轮仍不画列表</b> —— 先把「单会话历史可回看」做通，
 * 多会话切换留给下一轮（否则一次改太多，出了问题不好定位）。</p>
 */
const chat = useChatStore()
const auth = useAuthStore()

/** 移动端侧栏是否展开。 */
const sidebarOpen = ref(false)

/** 装配快照 —— 来自后端真实接口。 */
const assembly = ref<Record<string, unknown> | null>(null)
const assemblyError = ref('')

/**
 * ★ 站 11：改走统一 HTTP 层。
 *
 * <p>改造前是裸 {@code fetch('/api/assembly')} —— 不带 token、
 * 也不处理 401。站 9 之后 {@code /api/**} 全部要鉴权，于是这个面板必然报
 * 「HTTP 401」。<b>这正是「能力只接在一条路上」的形状</b>：
 * 鉴权只加在了走 {@code api/http} 的那些请求上，漏了这条裸 fetch。
 */
async function loadAssembly(): Promise<void> {
  try {
    assembly.value = await get<Record<string, unknown>>('/api/assembly')
  } catch (e) {
    assemblyError.value = e instanceof Error ? e.message : String(e)
  }
}

/**
 * ★ 阶段 B：会话按最近程度分桶（参考 ragent 的 AgentSidebar）。
 *
 * <p>分桶在前端做：后端只管「按最近活跃倒序返回」，
 * 「今天/昨天/7 天内」是纯展示语义，不该污染接口。</p>
 */
const groupedSessions = computed(() => {
  const now = new Date()
  const dayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const buckets: Record<string, ConversationSummary[]> = { 今天: [], 昨天: [], '7 天内': [], 更早: [] }
  for (const session of chat.sessions) {
    const t = session.lastTimeMs ?? NaN
    const label = Number.isNaN(t)
      ? '更早'
      : t >= dayStart
        ? '今天'
        : t >= dayStart - 864e5
          ? '昨天'
          : t >= dayStart - 7 * 864e5
            ? '7 天内'
            : '更早'
    buckets[label].push(session)
  }
  return Object.entries(buckets)
    .filter(([, items]) => items.length > 0)
    .map(([label, items]) => ({ label, items }))
})

/** ★ 阶段 B：「新建对话」—— 空窗口里重复点会原地复用（store 里幂等）。 */
function onNewChat(): void {
  chat.newConversation()
  sidebarOpen.value = false
}

/** ★ 阶段 B：切换到已有会话（拉历史）。 */
async function onOpenConversation(sessionId: string): Promise<void> {
  await chat.openConversation(sessionId)
  sidebarOpen.value = false
}

/** 401 监听：统一 HTTP 层派发，这里把状态置为未登录。 */
function onUnauthorized(): void {
  auth.markUnauthorized()
  // ★ 换人了：连会话列表一起清（别人的列表不能留在界面上）
  chat.reset()
}

onMounted(async () => {
  window.addEventListener(EVENT_UNAUTHORIZED, onUnauthorized)
  await auth.bootstrap()
})

/**
 * ★ 阶段 B：登录态变成 true 时加载会话列表与装配快照。
 *
 * <p><b>为什么不能只写在 onMounted 里</b>（这是浏览器核对抓到的真 bug）：
 * {@code onMounted} 在页面加载时只跑一次 —— 那一刻通常<b>还没登录</b>
 * （bootstrap 结论是未登录），于是加载被跳过；等用户登录成功、
 * 主界面重新渲染时 onMounted <b>不会重跑</b> ⇒ 会话列表与装配快照永远不加载。
 * 单测测不到这个：它发生在 App.vue 的生命周期里。</p>
 *
 * <p>用 watch + immediate：已登录时刷新页面立刻加载，登录成功那一刻也加载。</p>
 */
watch(
  () => auth.authenticated,
  (authed) => {
    if (!authed) {
      return
    }
    void loadAssembly()
    void chat.refreshSessions()
    // ★ 阶段 B8：刷新后回到上次停留的会话。
    //   ⚠️ 同样必须放在 watch 里而不是 onMounted —— 刷新时通常【还没登录】，
    //   登录发生在挂载之后；写在 onMounted 里这段恢复逻辑永远不会执行。
    const saved = chat.savedSessionId()
    if (saved) {
      void chat.openConversation(saved)
    }
  },
  { immediate: true },
)

onUnmounted(() => {
  window.removeEventListener(EVENT_UNAUTHORIZED, onUnauthorized)
})

/** 侧栏里的若干关键字段（后端快照里真实存在的键）。 */
function assemblyValue(key: string): string {
  const value = assembly.value?.[key]
  return value === undefined || value === null ? '—' : String(value)
}

/** 登出：服务端失效令牌 + 清本地 + 清对话。 */
async function onLogout(): Promise<void> {
  await auth.logout()
  chat.reset()
}
</script>

<template>
  <!-- ① 校验中：空白加载态。⚠️ 不能直接跳登录页，否则每次刷新都要重新登录 -->
  <div v-if="auth.checking" class="boot">
    <span class="boot-dot"></span>
    <span class="boot-dot"></span>
    <span class="boot-dot"></span>
  </div>

  <!-- ② 未登录：登录/注册页 -->
  <AuthView v-else-if="!auth.authenticated" />

  <!-- ③ 已登录：主界面 -->
  <div v-else class="shell">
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

      <!-- ★ 阶段 B：会话列表（不预创建空会话 ⇒ 这里只会出现「说过话」的会话） -->
      <section class="panel">
        <div class="panel-head">
          <h2 class="panel-title">对话</h2>
          <button class="btn btn-ghost btn-icon" type="button" title="开启新对话" @click="onNewChat">
            <AppIcon name="plus" :size="16" />
          </button>
        </div>
        <p v-if="chat.sessionsLoading" class="panel-loading">加载中…</p>
        <p v-else-if="chat.sessions.length === 0" class="session-empty">
          还没有对话。发第一句话就会新建一个。
        </p>
        <div v-else class="session-list">
          <template v-for="group in groupedSessions" :key="group.label">
            <p class="session-group-label">{{ group.label }}</p>
            <div
              v-for="item in group.items"
              :key="item.sessionId"
              class="session-item"
              :class="{ active: item.sessionId === chat.sessionId }"
              role="button"
              tabindex="0"
              @click="onOpenConversation(item.sessionId)"
              @keydown.enter="onOpenConversation(item.sessionId)"
            >
              <span class="session-title">{{ item.title }}</span>
              <button
                class="btn btn-ghost btn-icon session-del"
                type="button"
                title="删除会话"
                @click.stop="chat.removeConversation(item.sessionId)"
              >
                <AppIcon name="trash" :size="14" />
              </button>
            </div>
          </template>
        </div>
      </section>

      <!-- 本次会话：真实信息 -->
      <section class="panel">
        <h2 class="panel-title">当前会话</h2>
        <dl class="kv">
          <dt>会话号</dt>
          <dd class="mono">{{ chat.sessionId ?? '新对话（未创建）' }}</dd>
          <dt>消息数</dt>
          <dd>{{ chat.messages.length }}</dd>
          <dt>状态</dt>
          <dd>
            <span class="dot" :class="{ 'dot-live': chat.sending }"></span>
            {{ chat.sending ? '生成中' : '空闲' }}
          </dd>
        </dl>
        <button class="btn btn-ghost clear-btn" type="button" @click="onNewChat">
          <AppIcon name="plus" :size="14" />
          开启新对话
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

      <!-- 当前登录用户 + 登出 -->
      <section class="panel user-panel">
        <div class="user-row">
          <span class="user-avatar" aria-hidden="true">
            {{ (auth.user?.nickname || auth.user?.username || '?').slice(0, 1).toUpperCase() }}
          </span>
          <div class="user-meta">
            <span class="user-name">{{ auth.user?.nickname || auth.user?.username }}</span>
            <span class="user-id mono">{{ auth.user?.userId }}</span>
          </div>
        </div>
        <button class="btn btn-ghost logout-btn" type="button" @click="onLogout">
          退出登录
        </button>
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
          <span class="chip mono">{{ chat.sessionId ?? '新对话' }}</span>
          <button class="btn btn-ghost btn-icon" type="button" title="开启新对话" @click="onNewChat">
            <AppIcon name="plus" :size="16" />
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
/* ── 启动校验态 ──────────────────────────────────────────────────── */
.boot {
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  background: var(--c-bg);
}

.boot-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--c-text-faint);
  animation: dot-bounce 1.4s ease-in-out infinite;
}

.boot-dot:nth-child(2) {
  animation-delay: 0.16s;
}

.boot-dot:nth-child(3) {
  animation-delay: 0.32s;
}

.shell {
  display: flex;
  height: 100%;
  overflow: hidden;
}

/* ── 用户面板 ────────────────────────────────────────────────────── */
.user-panel {
  margin-top: auto;
}

.user-row {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.user-avatar {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--c-accent-soft);
  color: var(--c-accent);
  font-size: 13px;
  font-weight: 600;
}

.user-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.user-name {
  font-size: 13px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-id {
  font-size: 10.5px;
  color: var(--c-text-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.logout-btn {
  width: 100%;
  justify-content: center;
  border: 1px solid var(--c-border-strong);
  background: var(--c-surface);
  font-size: 12.5px;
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

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.session-list {
  display: flex;
  flex-direction: column;
  gap: 1px;
  margin-top: 4px;
}

.session-group-label {
  margin: 8px 0 2px;
  font-size: 11px;
  color: var(--c-text-faint);
}

.session-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 6px;
  cursor: pointer;
  color: var(--c-text-dim);
}

.session-item:hover {
  background: var(--c-surface-3);
}

.session-item.active {
  background: var(--c-accent-soft);
  color: var(--c-accent);
}

.session-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}

.session-del {
  opacity: 0;
}

.session-item:hover .session-del {
  opacity: 1;
}

.session-empty {
  margin: 6px 8px;
  font-size: 12px;
  color: var(--c-text-faint);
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
