import type { Component } from 'vue'
import {
  Aim,
  ChatDotRound,
  Clock,
  Collection,
  Connection,
  Cpu,
  DataAnalysis,
  Histogram,
  List,
  Odometer,
  Setting,
  Share,
  Tickets,
  Tools,
  User,
} from '@element-plus/icons-vue'

/**
 * ★ 站 110（批次 A）：<b>管理台导航配置</b> —— 目标后台那套信息架构。
 *
 * <h3>★ 为什么配置抽成单独文件</h3>
 * <p>导航是「路由表」与「侧栏」共同的事实 ⇒ 抽一份配置，
 * 守卫测试就能断言：<b>每个导航项都有落地路由</b>、<b>每个落地路由都在导航里</b>
 * ⇒ 不会出现「点得动但侧栏没有」或「侧栏有但点不动」。</p>
 *
 * <h3>★ status 的含义</h3>
 * <p>{@code ready} = 功能可用；{@code planned} = <b>批次 A 只给导航与占位页</b>，
 * 功能在对应批次交付（批次号写在 {@code batch} 里，页面上也会写明）。</p>
 */
export type NavStatus = 'ready' | 'planned'

export interface NavItem {
  /** 落地路由（与 router 的 path 一致 ⇒ 有守卫测试盯着）。 */
  path: string
  /** 侧栏显示名。 */
  title: string
  /** 图标（图标 + 文字，不做纯图标）。 */
  icon: Component
  /** 交付状态。 */
  status: NavStatus
  /** planned 项的交付批次。 */
  batch?: string
}

export interface NavGroup {
  /** 分组标题（回答「我现在在管哪一类东西」）。 */
  title: string
  items: NavItem[]
}

export const NAV_GROUPS: NavGroup[] = [
  {
    title: '概览',
    items: [{ path: '/dashboard', title: '管理看板', icon: DataAnalysis, status: 'ready' }],
  },
  {
    title: '智能体',
    items: [
      { path: '/agents', title: '智能体管理', icon: Cpu, status: 'planned', batch: '批次 B' },
      { path: '/skills', title: '技能管理', icon: Tools, status: 'planned', batch: '批次 C' },
    ],
  },
  {
    title: '知识',
    items: [
      { path: '/knowledge', title: '知识库管理', icon: Collection, status: 'ready' },
      { path: '/graph', title: '知识图谱', icon: Share, status: 'planned', batch: '批次 F' },
    ],
  },
  {
    title: '意图管理',
    items: [
      { path: '/intent-tree', title: '意图树配置', icon: Aim, status: 'ready' },
      { path: '/intents', title: '意图列表', icon: List, status: 'planned', batch: '批次 D' },
    ],
  },
  {
    title: '数据通道',
    items: [
      { path: '/pipelines', title: '流水线管理', icon: Odometer, status: 'planned', batch: '批次 E' },
      { path: '/pipeline-tasks', title: '流水线任务', icon: Histogram, status: 'planned', batch: '批次 E' },
    ],
  },
  {
    title: '运营',
    items: [
      { path: '/query-mappings', title: '关键词映射', icon: Tickets, status: 'ready' },
      { path: '/traces', title: '链路追踪', icon: Connection, status: 'ready' },
      { path: '/changes', title: '审计日志', icon: Clock, status: 'ready' },
    ],
  },
  {
    title: '系统',
    items: [
      { path: '/users', title: '用户管理', icon: User, status: 'ready' },
      { path: '/sample-questions', title: '示例问题', icon: ChatDotRound, status: 'ready' },
      { path: '/system', title: '系统设置', icon: Setting, status: 'ready' },
    ],
  },
]

/** 摊平后的导航项（守卫测试用）。 */
export const NAV_ITEMS: NavItem[] = NAV_GROUPS.flatMap((group) => group.items)
