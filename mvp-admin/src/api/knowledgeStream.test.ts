import { describe, expect, it } from 'vitest'
import { backoffDelay } from './knowledgeStream'

/**
 * 重连退避的契约测试。
 *
 * <p><b>为什么退避要单独测</b>：退避算错的现场表现是
 * 「后端一挂，前端疯狂重连」——浏览器里很难看出是退避公式的问题，
 * 而且这个公式一旦错了就是<b>流量事故</b>。
 * 把它写成纯函数就能直接钉住边界。</p>
 */
describe('SSE 重连退避', () => {
  it('第一次重连等 baseDelay', () => {
    expect(backoffDelay(1, 1000, 30_000)).toBe(1000)
  })

  it('逐次翻倍', () => {
    expect(backoffDelay(2, 1000, 30_000)).toBe(2000)
    expect(backoffDelay(3, 1000, 30_000)).toBe(4000)
    expect(backoffDelay(4, 1000, 30_000)).toBe(8000)
  })

  it('有上限，不会无限增长', () => {
    expect(backoffDelay(10, 1000, 30_000)).toBe(30_000)
    expect(backoffDelay(50, 1000, 30_000)).toBe(30_000)
  })

  it('attempt 小于 1 时按 1 处理（不返回 0 毫秒的忙等）', () => {
    expect(backoffDelay(0, 1000, 30_000)).toBe(1000)
    expect(backoffDelay(-3, 1000, 30_000)).toBe(1000)
  })
})
