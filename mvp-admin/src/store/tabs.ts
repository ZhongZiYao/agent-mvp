import { defineStore } from 'pinia'
import { ref } from 'vue'
import type { RouteLocationNormalizedLoaded } from 'vue-router'

/**
 * 标签页状态 —— <b>按路由开页，保留已访问的路由</b>。
 *
 * <h3>为什么要有它</h3>
 * <p>后台系统常见的「多页签」体验：点过的页面留在标签栏上，
 * 可以来回切，而不是每次都从菜单重新进。
 * <b>标签页是「已访问路由的投影」</b> —— 状态只存在这一处，
 * 路由一变就开页，标签页不负责任何业务状态。</p>
 *
 * <h3>★ 为什么持久化到 localStorage</h3>
 * <p>刷新后标签页还在 ⇒ 用户不会被「刷新一下就找不到刚才那个页」打断。
 * 登出时 {@code reset()} 清掉 —— <b>换人登不能看到上一个人的标签页</b>。</p>
 */

/** 一条标签。 */
export interface TabItem {
  /** 唯一标识 —— 用完整路径（含 query），区分同一路由的不同参数。 */
  key: string
  /** 展示名。 */
  title: string
  /** 跳转目标。 */
  path: string
}

const STORAGE_KEY = 'mvp-admin.tabs'

/** 从本地存储恢复标签页（损坏的 JSON 一律当空 —— 不让坏数据卡住启动）。 */
function load(): TabItem[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) {
      return []
    }
    const parsed: unknown = JSON.parse(raw)
    if (!Array.isArray(parsed)) {
      return []
    }
    return parsed.filter(
      (item): item is TabItem =>
        !!item &&
        typeof item === 'object' &&
        typeof (item as TabItem).key === 'string' &&
        typeof (item as TabItem).path === 'string',
    )
  } catch {
    return []
  }
}

/** 写回本地存储（写不进去也不该阻断交互）。 */
function save(tabs: TabItem[]): void {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(tabs))
  } catch {
    // 隐私模式 / 配额满 —— 只影响持久化，不影响功能
  }
}

/** 取标签标题：路由 meta › 路由名 › 路径。 */
function titleOf(route: RouteLocationNormalizedLoaded): string {
  const metaTitle = route.meta?.title
  if (typeof metaTitle === 'string' && metaTitle.length > 0) {
    return metaTitle
  }
  if (route.name) {
    return String(route.name)
  }
  return route.path
}

export const useTabsStore = defineStore('tabs', () => {
  const tabs = ref<TabItem[]>(load())
  const activeKey = ref('')

  /**
   * 路由变化时调用：已存在同 key 标签则只切换激活态，否则追加新标签。
   */
  function openTab(route: RouteLocationNormalizedLoaded): void {
    const key = route.fullPath
    activeKey.value = key
    if (tabs.value.some((tab) => tab.key === key)) {
      return
    }
    tabs.value = [...tabs.value, { key, title: titleOf(route), path: route.fullPath }]
    save(tabs.value)
  }

  /**
   * 关闭标签。
   *
   * @returns 若关掉的是当前激活标签，返回「该跳过去的路径」；否则返回 null
   *          （<b>由调用方导航</b> —— store 不引 router，避免模块循环依赖）
   */
  function closeTab(key: string): string | null {
    const index = tabs.value.findIndex((tab) => tab.key === key)
    if (index === -1) {
      return null
    }
    tabs.value = tabs.value.filter((tab) => tab.key !== key)
    save(tabs.value)
    if (activeKey.value !== key) {
      return null
    }
    const next = tabs.value[index] || tabs.value[index - 1]
    activeKey.value = next ? next.key : ''
    return next ? next.path : null
  }

  /** 清空（登出时调用）。 */
  function reset(): void {
    tabs.value = []
    activeKey.value = ''
    save(tabs.value)
  }

  return { tabs, activeKey, openTab, closeTab, reset }
})
