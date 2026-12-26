import type { RouteRecordRaw } from 'vue-router'

/**
 * ★ 站 110（批次 A）：<b>路由表（纯数据）</b>。
 *
 * <h3>★ 为什么组件用「懒加载」</h3>
 * <p>① 首屏更快（只加载当前页）；② <b>守卫测试能安全地 import 这张表</b>——
 * 直接 import 页面组件会把 {@code element-plus} 的样式链拖进 Node 测试环境
 * （实测报「Unknown file extension ".css"」）⇒ 路由表与组件解耦，测试只碰数据。</p>
 *
 * <h3>★ 旧入口为什么是 redirect 而不是删</h3>
 * <p>已经发给别人的链接（书签、截图、别的系统的跳转）不该 404
 * ⇒ 7 个旧路由保留为 redirect，落到新位置。</p>
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/LoginView.vue'),
    // ★ public 标记：这个页面【不需要登录】——
    //   没有它，已登录用户刷新登录页会被守卫弹回首页，体验很怪。
    meta: { title: '登录', public: true },
  },
  {
    path: '/',
    component: () => import('@/layouts/MainLayout.vue'),
    children: [
      { path: '', redirect: '/dashboard' },

      // ── 概览 ──────────────────────────────────────────────
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/dashboard/DashboardView.vue'),
        meta: { title: '管理看板' },
      },

      // ── 智能体 ────────────────────────────────────────────
      {
        path: 'agents',
        name: 'Agents',
        component: () => import('@/views/agents/AgentsView.vue'),
        meta: { title: '智能体管理' },
      },
      {
        path: 'agents/:id/prompts',
        name: 'AgentPrompts',
        component: () => import('@/views/agents/AgentPromptsView.vue'),
        meta: { title: '智能体人设' },
      },
      {
        path: 'skills',
        name: 'Skills',
        component: () => import('@/views/skills/SkillsView.vue'),
        meta: { title: '技能管理' },
      },
      {
        path: 'tool-groups',
        name: 'ToolGroups',
        component: () => import('@/views/skills/ToolGroupsView.vue'),
        meta: { title: '工具分组' },
      },
      {
        path: 'skills/new',
        name: 'SkillNew',
        component: () => import('@/views/skills/SkillEditorView.vue'),
        meta: { title: '新建技能' },
      },
      {
        path: 'skills/:code',
        name: 'SkillEdit',
        component: () => import('@/views/skills/SkillEditorView.vue'),
        meta: { title: '编辑技能' },
      },

      // ── 知识 ──────────────────────────────────────────────
      {
        path: 'knowledge',
        name: 'Knowledge',
        component: () => import('@/views/knowledge/KnowledgeView.vue'),
        meta: { title: '知识库管理' },
      },
      {
        path: 'knowledge/:docId/chunks',
        name: 'KnowledgeChunks',
        component: () => import('@/views/knowledge/ChunkConsoleView.vue'),
        meta: { title: '块纠错' },
      },
      {
        path: 'graph',
        name: 'Graph',
        component: () => import('@/views/graph/GraphView.vue'),
        meta: { title: '知识图谱' },
      },

      // ── 意图管理 ──────────────────────────────────────────
      {
        path: 'intent-tree',
        name: 'IntentTree',
        component: () => import('@/views/intents/IntentTreeView.vue'),
        meta: { title: '意图树配置' },
      },
      {
        path: 'intents',
        name: 'Intents',
        component: () => import('@/views/intents/IntentsView.vue'),
        meta: { title: '意图列表' },
      },

      // ── 数据通道 ──────────────────────────────────────────
      {
        path: 'pipelines',
        name: 'Pipelines',
        component: () => import('@/views/pipelines/PipelinesView.vue'),
        meta: { title: '流水线管理' },
      },
      {
        path: 'pipeline-tasks',
        name: 'PipelineTasks',
        component: () => import('@/views/pipelines/PipelineTasksView.vue'),
        meta: { title: '流水线任务' },
      },

      // ── 运营 ──────────────────────────────────────────────
      {
        path: 'query-mappings',
        name: 'QueryMappings',
        component: () => import('@/views/ops/QueryMappingsView.vue'),
        meta: { title: '关键词映射' },
      },
      {
        path: 'traces',
        name: 'Traces',
        component: () => import('@/views/ops/TracesView.vue'),
        meta: { title: '链路追踪' },
      },
      {
        path: 'changes',
        name: 'ChangeLog',
        component: () => import('@/views/dashboard/ChangeLogView.vue'),
        meta: { title: '审计日志' },
      },

      // ── 系统 ──────────────────────────────────────────────
      {
        path: 'users',
        name: 'Users',
        component: () => import('@/views/users/UsersView.vue'),
        meta: { title: '用户管理' },
      },
      {
        path: 'sample-questions',
        name: 'SampleQuestions',
        component: () => import('@/views/ops/SampleQuestionsView.vue'),
        meta: { title: '示例问题' },
      },
      {
        path: 'system',
        name: 'System',
        component: () => import('@/views/settings/SystemSettingsView.vue'),
        meta: { title: '系统设置' },
      },

      // ── ★ 旧入口：301 到新位置（能力不删，只挪入口）──────────
      { path: 'chunks', redirect: '/knowledge' },
      { path: 'prompts', redirect: '/agents/default/prompts' },
      { path: 'intent-rules', redirect: '/intent-tree' },
      { path: 'admin-config', redirect: '/sample-questions' },
      { path: 'conversations', redirect: { path: '/traces', query: { tab: 'sessions' } } },
      { path: 'dialog-audit', redirect: { path: '/changes', query: { tab: 'dialog' } } },
      { path: 'knowledge-ops', redirect: { path: '/knowledge', query: { tab: 'gaps' } } },
    ],
  },
]

export default routes
