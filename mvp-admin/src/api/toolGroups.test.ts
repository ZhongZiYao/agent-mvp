import { beforeEach, describe, expect, it, vi } from 'vitest'
import { fetchSkills, updateSkill } from './toolGroups'
import { clearAuth, setAuth } from './auth'

/**
 * ★ 站 113（批次 C）：<b>技能管理 API</b> 的契约测试。
 *
 * <p>★ 钉的是「启停这两个字段必须原样送到后端」—— 因为它<b>真的决定模型这一轮能用什么工具</b>，
 * 字段名错了/漏了 ⇒ 页面看着能改、实际不生效（假功能）。</p>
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

describe('工具组管理 API', () => {
  beforeEach(() => {
    clearAuth()
    setAuth('token-abc', { userId: 'u-1', username: 'admin', role: 'ADMIN' })
    vi.unstubAllGlobals()
    stubFetch()
  })

  it('列表走 GET /api/admin/tool-groups', async () => {
    await fetchSkills()
    const call = lastCall()
    expect(call.method).toBe('GET')
    expect(call.url).toContain('/api/admin/tool-groups')
  })

  it('★ 停用必须带上 enabled=false（★ 漏了这个字段 = 停用不生效）', async () => {
    await updateSkill('refund', {
      label: '退款',
      enabled: false,
      defaultActive: false,
      boundIntents: [],
      tools: [],
    })
    const call = lastCall()
    expect(call.method).toBe('PUT')
    expect(call.url).toContain('/api/admin/tool-groups/refund')
    expect(call.body).toContain('"enabled":false')
  })

  it('★ 默认激活与绑定意图也要带上去', async () => {
    await updateSkill('order', {
      label: '订单与物流',
      enabled: true,
      defaultActive: true,
      boundIntents: ['order', 'logistics'],
      tools: ['query_order_status'],
    })
    const body = lastCall().body ?? ''
    expect(body).toContain('"defaultActive":true')
    expect(body).toContain('order')
  })
})
