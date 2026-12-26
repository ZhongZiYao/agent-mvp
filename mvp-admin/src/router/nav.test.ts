import { describe, expect, it } from 'vitest'
import { NAV_GROUPS, NAV_ITEMS } from './nav'
import routes from './routes'
import { ADMIN_ONLY_PATHS, isAdminOnlyPath } from '@/views/users/access'

/**
 * ★ 站 110（批次 A）：<b>导航 / 路由表 / 管理员名单 三者必须对齐</b>。
 *
 * <h3>★ 为什么这三条要钉住</h3>
 * <p>导航重排把「配置（nav.ts）」「路由（router/index.ts）」「谁能进（access.ts）」
 * 拆到了三个文件 ⇒ 它们会漂：</p>
 * <ul>
 *   <li>配置里有、路由里没有 ⇒ 侧栏点得动但进不去（空白/404）；</li>
 *   <li>路由里有、配置里没有 ⇒ 页面能访问但侧栏没有入口（找不着）；</li>
 *   <li>两者都有、但不在管理员名单里 ⇒ 普通用户能看到入口，点了报 403。</li>
 * </ul>
 */

const routePaths = routes
  .flatMap((route) => [route.path, ...(route.children ?? []).map((child) => `/${child.path}`)])
  .filter((path) => path && !path.startsWith('/:'))

describe('导航与路由表对齐', () => {
  it('每个导航项都有落地路由', () => {
    const missing = NAV_ITEMS.filter((item) => !routePaths.includes(item.path)).map((i) => i.path)
    expect(missing).toEqual([])
  })

  it('★ 每个落地路由都在导航里（除了两个子页）', () => {
    // 子页：块纠错（文档的下一层）、人设（智能体的下一层）、
    //       技能新建/编辑页、工具分组页 ⇒ 都由父页进入，不在侧栏
    const subPages = [
      '/knowledge/:docId/chunks',
      '/agents/:id/prompts',
      '/skills/new',
      '/skills/:code',
      '/tool-groups',
    ]
    const navPaths = new Set(NAV_ITEMS.map((item) => item.path))
    // ★ 旧入口（redirect）本来就不该出现在侧栏 ⇒ 先排除
    const redirectPaths = routes
      .flatMap((r) => r.children ?? [])
      .filter((r) => r.redirect)
      .map((r) => `/${r.path}`)
    const orphans = routePaths
      .filter((path) => path !== '/' && path !== '/login' && !path.startsWith('/:'))
      .filter((path) => !navPaths.has(path))
      .filter((path) => !subPages.includes(path))
      .filter((path) => !redirectPaths.includes(path))
    expect(orphans).toEqual([])
  })

  it('路径不重复', () => {
    const paths = NAV_ITEMS.map((item) => item.path)
    expect(new Set(paths).size).toBe(paths.length)
  })
})

describe('★ 旧入口必须 301 到新位置（能力不删，只挪入口）', () => {
  const REDIRECTS: Array<[string, string]> = [
    ['/chunks', '/knowledge'],
    ['/prompts', '/agents/default/prompts'],
    ['/intent-rules', '/intent-tree'],
    ['/admin-config', '/sample-questions'],
    ['/conversations', '/traces'],
    ['/dialog-audit', '/changes'],
    ['/knowledge-ops', '/knowledge'],
  ]

  it.each(REDIRECTS)('%s → %s', (from, to) => {
    const route = routes
      .flatMap((r) => [r, ...(r.children ?? [])])
      .find((r) => `/${r.path}` === from)
    expect(route, `缺少旧入口 ${from} 的 redirect`).toBeDefined()
    const target = route?.redirect
    const targetPath =
      typeof target === 'string'
        ? target
        : typeof target === 'object' && target !== null && 'path' in target
          ? String((target as { path: string }).path)
          : ''
    expect(targetPath).toBe(to)
  })
})

describe('管理台整站都是管理员专属', () => {
  it('每个导航项都在管理员名单里', () => {
    const missing = NAV_ITEMS.filter((item) => !isAdminOnlyPath(item.path)).map((i) => i.path)
    expect(missing).toEqual([])
  })

  it('管理员名单里的路径都真的存在', () => {
    const known = new Set(routePaths)
    const unknown = ADMIN_ONLY_PATHS.filter((path) => !known.has(path))
    expect(unknown).toEqual([])
  })
})

describe('导航结构', () => {
  it('分组不重复、每组都有条目', () => {
    const titles = NAV_GROUPS.map((group) => group.title)
    expect(new Set(titles).size).toBe(titles.length)
    for (const group of NAV_GROUPS) {
      expect(group.items.length).toBeGreaterThan(0)
    }
  })

  it('★ 未交付的项必须写明批次（占位页不能只写「暂不可用」）', () => {
    for (const item of NAV_ITEMS.filter((i) => i.status === 'planned')) {
      expect(item.batch, `${item.path} 没写交付批次`).toBeTruthy()
    }
  })
})
