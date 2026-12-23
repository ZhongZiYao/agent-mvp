import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { pinia } from '@/store'
import { useAuthStore } from '@/store/auth'
import MainLayout from '@/layouts/MainLayout.vue'
import LoginView from '@/views/LoginView.vue'
import KnowledgeView from '@/views/knowledge/KnowledgeView.vue'
import DashboardView from '@/views/dashboard/DashboardView.vue'
import ChangeLogView from '@/views/dashboard/ChangeLogView.vue'
import UsersView from '@/views/users/UsersView.vue'
import ChunkConsoleView from '@/views/chunks/ChunkConsoleView.vue'
import ConversationsView from '@/views/ops/ConversationsView.vue'
import DialogAuditView from '@/views/ops/DialogAuditView.vue'
import KnowledgeOpsView from '@/views/ops/KnowledgeOpsView.vue'
import PromptSlotsView from '@/views/ops/PromptSlotsView.vue'
import SystemOverviewView from '@/views/ops/SystemOverviewView.vue'
import IntentRulesView from '@/views/ops/IntentRulesView.vue'
import TracesView from '@/views/ops/TracesView.vue'
import AdminConfigView from '@/views/ops/AdminConfigView.vue'

/**
 * 路由表 —— <b>只有三处</b>：登录、布局壳、知识库。
 *
 * <p>★ 为什么要用布局壳做父路由：标签页 / 面包屑 / 顶栏都属于「壳」，
 * 挂在父路由上 ⇒ 切页时壳不重建（页面状态不丢）。</p>
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: LoginView,
    // ★ public 标记：这个页面【不需要登录】——
    //   没有它，已登录用户刷新登录页会被守卫弹回知识库，体验很怪。
    meta: { title: '登录', public: true },
  },
  {
    path: '/',
    component: MainLayout,
    children: [
      { path: '', redirect: '/knowledge' },
      {
        path: 'knowledge',
        name: 'Knowledge',
        component: KnowledgeView,
        meta: { title: '知识库' },
      },
      // ★ 站 97：管理看板（基于已有的调用轨迹，不新增埋点）
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: DashboardView,
        meta: { title: '管理看板' },
      },
      // ★ 站 97：配置变更审计（谁改了什么）
      {
        path: 'changes',
        name: 'ChangeLog',
        component: ChangeLogView,
        meta: { title: '变更审计' },
      },
      // ★ 站 98：账号与角色（提权入口）
      {
        path: 'users',
        name: 'Users',
        component: UsersView,
        meta: { title: '账号与角色' },
      },
      // ★ 站 100：块纠错（知识域的人工纠错面）
      {
        path: 'chunks',
        name: 'Chunks',
        component: ChunkConsoleView,
        meta: { title: '块纠错' },
      },
      // ★ 站 101：运营视角的对话数据（跨用户）
      {
        path: 'conversations',
        name: 'Conversations',
        component: ConversationsView,
        meta: { title: '会话与消息' },
      },
      {
        path: 'dialog-audit',
        name: 'DialogAudit',
        component: DialogAuditView,
        meta: { title: '对话审计' },
      },
      // ★ 站 103：知识运营闭环（缺口 → 候选 → 审批 → 发布）
      {
        path: 'knowledge-ops',
        name: 'KnowledgeOps',
        component: KnowledgeOpsView,
        meta: { title: '知识运营' },
      },
      // ★ 站 104：提示词槽位（改提示词不用发版）
      {
        path: 'prompts',
        name: 'Prompts',
        component: PromptSlotsView,
        meta: { title: '提示词槽位' },
      },
      // ★ 站 105：系统与工具总览（只读 + 脱敏）
      {
        path: 'system',
        name: 'System',
        component: SystemOverviewView,
        meta: { title: '系统总览' },
      },
      // ★ 站 106：意图规则（★ 尚未接进判定链路）
      {
        path: 'intent-rules',
        name: 'IntentRules',
        component: IntentRulesView,
        meta: { title: '意图规则' },
      },
      // ★ 站 107：链路追踪管理台
      {
        path: 'traces',
        name: 'Traces',
        component: TracesView,
        meta: { title: '链路追踪' },
      },
      // ★ 站 108：示例问题 + 查询词映射
      {
        path: 'admin-config',
        name: 'AdminConfig',
        component: AdminConfigView,
        meta: { title: '示例与映射' },
      },
    ],
  },
  // 兜底：未知路径回知识库（登录页由守卫单独处理）
  { path: '/:pathMatch(.*)*', redirect: '/knowledge' },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

/**
 * 全局守卫 —— <b>未登录一律跳登录页</b>。
 *
 * <h3>★ 为什么守卫里先 {@code await auth.bootstrap()}</h3>
 * <p>本地有 token 不代表服务端认它（可能已过期）。
 * <b>但这也不能变成「每次刷新都跳登录页」</b> ——
 * 所以启动时异步校验一次，校验期间（{@code checking}）界面显示加载态。</p>
 *
 * <h3>★ 403 不在这里处理</h3>
 * <p>「不是管理员」<b>不是未登录</b>：跳登录页只会让用户反复登录却还是进不去。
 * 所以守卫只管「登录没登录」，角色判定交给界面（403 页）。</p>
 */
router.beforeEach(async (to) => {
  const auth = useAuthStore(pinia)
  await auth.bootstrap()

  if (to.meta.public) {
    // 已登录就别停在登录页
    return auth.authenticated ? { path: '/knowledge' } : true
  }

  if (!auth.authenticated) {
    return {
      path: '/login',
      query: to.fullPath === '/' ? {} : { redirect: to.fullPath },
    }
  }

  return true
})

export default router
