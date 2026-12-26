import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  activateAgent,
  createAgent,
  deleteAgent,
  fetchAgentPrompts,
  fetchAgents,
  resetAgentPrompt,
  saveAgentPrompt,
} from './agents'
import { clearAuth, setAuth } from './auth'

/**
 * ★ 站 112（批次 B）：<b>智能体管理 API</b> 的契约测试。
 *
 * <p>★ 钉的是三件容易错的事：</p>
 * <ol>
 *   <li>路径里的 id 要 <b>URL 编码</b>（槽位键带点号与前缀，别让它裸奔）；</li>
 *   <li>槽位接口挂在<b>智能体下面</b>（{@code /agents/{id}/prompts}），不是全局那套；</li>
 *   <li>保存/恢复默认都走 <b>PUT / POST</b>，别写成 GET。</li>
 * </ol>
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

describe('智能体管理 API', () => {
  beforeEach(() => {
    clearAuth()
    setAuth('token-abc', { userId: 'u-1', username: 'admin', role: 'ADMIN' })
    vi.unstubAllGlobals()
    stubFetch()
  })

  it('列表走 GET /api/admin/agents', async () => {
    await fetchAgents()
    const call = lastCall()
    expect(call.method).toBe('GET')
    expect(call.url).toContain('/api/admin/agents')
  })

  it('新建走 POST 且带名字与前缀', async () => {
    await createAgent({ name: '退款助手', description: 'd', promptPrefix: 'refund.' })
    const call = lastCall()
    expect(call.method).toBe('POST')
    expect(call.body).toContain('退款助手')
    expect(call.body).toContain('refund.')
  })

  it('★ 激活走 POST /agents/{id}/activate', async () => {
    await activateAgent('ag-1')
    const call = lastCall()
    expect(call.method).toBe('POST')
    expect(call.url).toContain('/api/admin/agents/ag-1/activate')
  })

  it('★ 槽位列表挂在智能体下面（★ 不是全局那套）', async () => {
    await fetchAgentPrompts('ag-1')
    const call = lastCall()
    expect(call.url).toContain('/api/admin/agents/ag-1/prompts')
  })

  it('★ 保存槽位：PUT + 槽位键要编码', async () => {
    await saveAgentPrompt('ag-1', 'refund.system.core', '新的人设')
    const call = lastCall()
    expect(call.method).toBe('PUT')
    expect(call.url).toContain('/api/admin/agents/ag-1/prompts/refund.system.core')
    expect(call.body).toContain('新的人设')
  })

  it('★ 恢复默认：POST /reset', async () => {
    await resetAgentPrompt('ag-1', 'system.core')
    const call = lastCall()
    expect(call.method).toBe('POST')
    expect(call.url).toContain('/api/admin/agents/ag-1/prompts/system.core/reset')
  })

  it('删除走 DELETE', async () => {
    await deleteAgent('ag-1')
    const call = lastCall()
    expect(call.method).toBe('DELETE')
    expect(call.url).toContain('/api/admin/agents/ag-1')
  })
})
