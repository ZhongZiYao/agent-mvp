import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest'
import { deleteMemory, listMemories } from './memory'
import type { MemoryItem } from './memory'

/**
 * ★ 站 32 阶段三：长期记忆接口封装。
 *
 * <p>钉两件事：① 走统一 HTTP 层（带鉴权、处理 401）；② 删除是 DELETE 到正确的路径。</p>
 */
describe('memory api', () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal('fetch', fetchMock)
    window.localStorage.clear()
    window.localStorage.setItem('mvp.auth.token', 'test-token')
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('列出记忆时带鉴权头并返回 data', async () => {
    const items: MemoryItem[] = [
      {
        id: '1',
        content: '只接受电子发票',
        category: 'PREFERENCE',
        categoryLabel: '偏好',
        sourceType: 'BACKGROUND',
        sourceMessageId: 'm1',
        expressedAt: '2026-12-10T10:00:00',
        createdAt: '2026-12-10T10:00:00',
      },
    ]
    fetchMock.mockResolvedValue({
      status: 200,
      ok: true,
      json: async () => ({ code: 0, message: 'ok', data: items }),
    })

    const result = await listMemories()

    expect(result).toHaveLength(1)
    expect(result[0].content).toBe('只接受电子发票')
    const [, init] = fetchMock.mock.calls[0]
    expect((init.headers as Record<string, string>).Authorization).toContain('test-token')
  })

  it('删除记忆走 DELETE 且路径带 id', async () => {
    fetchMock.mockResolvedValue({
      status: 200,
      ok: true,
      json: async () => ({ code: 0, message: 'ok', data: null }),
    })

    await deleteMemory('42')

    const [path, init] = fetchMock.mock.calls[0]
    expect(path).toBe('/api/memories/42')
    expect(init.method).toBe('DELETE')
  })
})
