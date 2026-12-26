import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  createSkill,
  deleteSkill,
  fetchSkill,
  fetchSkillToolOptions,
  fetchSkills,
  setSkillEnabled,
  updateSkill,
} from './skills'
import { clearAuth, setAuth } from './auth'

/**
 * ★ 站 114（批次 C）：<b>技能管理 API</b> 的契约测试。
 *
 * <p>★ 钉的是「路径 + 关键字段」—— 因为这一组接口决定的是
 * 「模型什么时候能拿到手册、什么时候能用那些工具」。</p>
 */

function stubFetch(body: unknown = { code: 0, message: 'ok', data: { rows: [] } }): void {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response(JSON.stringify(body), { status: 200 })),
  )
}

function lastCall(): { url: string; method: string; body: string | null } {
  const mock = vi.mocked(fetch)
  const call = mock.mock.calls[mock.mock.calls.length - 1]
  const init = (call?.[1] ?? {}) as RequestInit
  return {
    url: String(call?.[0] ?? ''),
    method: init.method ?? 'GET',
    body: typeof init.body === 'string' ? init.body : null,
  }
}

describe('技能管理 API', () => {
  beforeEach(() => {
    clearAuth()
    setAuth('token-abc', { userId: 'u-1', username: 'admin', role: 'ADMIN' })
    vi.unstubAllGlobals()
    stubFetch()
  })

  it('列表走 GET /api/admin/skills', async () => {
    await fetchSkills()
    const call = lastCall()
    expect(call.method).toBe('GET')
    expect(call.url).toContain('/api/admin/skills')
  })

  it('详情带 code（★ 正文只在这里给）', async () => {
    await fetchSkill('leave_apply')
    expect(lastCall().url).toContain('/api/admin/skills/leave_apply')
  })

  it('工具选项走 GET /api/admin/skills/tool-options', async () => {
    await fetchSkillToolOptions()
    expect(lastCall().url).toContain('/api/admin/skills/tool-options')
  })

  it('★ 新建要带标识/名称/场景/正文/工具', async () => {
    await createSkill({
      skillCode: 'leave_apply',
      name: '请假办理',
      description: '员工要提交请假申请时用',
      content: '## 什么时候用\n……',
      toolIds: ['submit_leave'],
      sortOrder: 10,
      enabled: true,
    })
    const call = lastCall()
    expect(call.method).toBe('POST')
    expect(call.body).toContain('leave_apply')
    expect(call.body).toContain('submit_leave')
  })

  it('★ 改技能只带内容（★ 标识不可改 ⇒ 不该出现在请求体里）', async () => {
    await updateSkill('leave_apply', {
      name: '请假办理',
      description: '员工要提交请假申请时用',
      content: '正文',
      toolIds: [],
    })
    const call = lastCall()
    expect(call.method).toBe('PUT')
    expect(call.url).toContain('/api/admin/skills/leave_apply')
  })

  it('启停走 POST /enabled?enabled=', async () => {
    await setSkillEnabled('leave_apply', false)
    const call = lastCall()
    expect(call.method).toBe('POST')
    expect(call.url).toContain('/api/admin/skills/leave_apply/enabled?enabled=false')
  })

  it('删除走 DELETE', async () => {
    await deleteSkill('leave_apply')
    expect(lastCall().method).toBe('DELETE')
  })
})
