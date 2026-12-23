import { describe, expect, it } from 'vitest'
import { isAdminOnlyPath, isAdminRole, roleLabel } from './access'

/**
 * ★ 站 98：<b>「哪些页面要管理员」</b>的契约测试。
 *
 * <p>★ 这个判定只写过一次，而且写错过：
 * 改造前只管 {@code /knowledge} ⇒ 非管理员敲 {@code /dashboard} 的 URL
 * ⇒ 前端照常发请求 ⇒ 后端 403 ⇒ 表现为「看板的请求有问题」。</p>
 *
 * <p>★ 钉住三件事：<b>四个管理页都在名单里</b>、
 * <b>普通页面不在</b>、<b>前缀不能误伤</b>（{@code /knowledge-foo} 不是管理页）。</p>
 */

describe('管理员专属页面判定', () => {
  it('四个管理页都要管理员', () => {
    expect(isAdminOnlyPath('/knowledge')).toBe(true)
    expect(isAdminOnlyPath('/dashboard')).toBe(true)
    expect(isAdminOnlyPath('/changes')).toBe(true)
    expect(isAdminOnlyPath('/users')).toBe(true)
  })

  it('普通页面不要管理员', () => {
    expect(isAdminOnlyPath('/login')).toBe(false)
    expect(isAdminOnlyPath('/')).toBe(false)
    expect(isAdminOnlyPath('')).toBe(false)
    expect(isAdminOnlyPath(null)).toBe(false)
    expect(isAdminOnlyPath(undefined)).toBe(false)
  })

  it('★ 前缀必须精确到路径段（/knowledge-foo 不是管理页）', () => {
    expect(isAdminOnlyPath('/knowledge-foo')).toBe(false)
    expect(isAdminOnlyPath('/dashboardx')).toBe(false)
    expect(isAdminOnlyPath('/usersomething')).toBe(false)
  })

  it('子路径算管理页，查询串与 hash 不影响判定', () => {
    expect(isAdminOnlyPath('/users/abc')).toBe(true)
    expect(isAdminOnlyPath('/dashboard?limit=10')).toBe(true)
    expect(isAdminOnlyPath('/changes#top')).toBe(true)
  })
})

describe('角色展示名', () => {
  it('ADMIN 显示管理员，其余显示普通用户', () => {
    expect(roleLabel('ADMIN')).toBe('管理员')
    expect(roleLabel('admin')).toBe('管理员')
    expect(roleLabel('USER')).toBe('普通用户')
    expect(roleLabel('')).toBe('普通用户')
    expect(roleLabel(null)).toBe('普通用户')
  })
})

describe('★ 能不能进管理台', () => {
  it('只有 ADMIN 算管理员（★ 空值一律当普通用户 —— 宁可少给权限）', () => {
    expect(isAdminRole('ADMIN')).toBe(true)
    expect(isAdminRole('admin')).toBe(true)
    expect(isAdminRole(' Admin ')).toBe(true)
    expect(isAdminRole('USER')).toBe(false)
    expect(isAdminRole('')).toBe(false)
    expect(isAdminRole(null)).toBe(false)
    expect(isAdminRole(undefined)).toBe(false)
  })
})
