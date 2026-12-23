import { describe, expect, it } from 'vitest'
import { buildSignal, signalNote } from './signal'
import type { DashboardOverview } from '@/types/api'

/**
 * ★ 站 100：健康度信号带的口径。
 *
 * <p>★ 钉的是「分母 = 全部轮次」⇒ 三段之和恒等于 1
 * ⇒ 色带的长度就是真实的轮次构成。</p>
 */
function overview(overrides: Partial<DashboardOverview> = {}): DashboardOverview {
  return {
    turns: 100,
    sessions: 10,
    avgCostMs: 2000,
    avgTokens: 7000,
    avgToolCalls: 1,
    toolCalls: 100,
    toolFailures: 0,
    toolFailureRate: 0,
    degradedTurns: 0,
    degradeRate: 0,
    errorTurns: 0,
    avgClassifierMs: 1200,
    avgClassifierTokens: 400,
    classifierShare: 0.6,
    resolution: 0.01,
    口径: '测试口径',
    ...overrides,
  }
}

describe('信号带', () => {
  it('分母 = 全部轮次，三段之和为 1', () => {
    const signal = buildSignal(overview({ turns: 100, degradedTurns: 5, errorTurns: 3 }))
    expect(signal.total).toBe(100)
    const sum = signal.segments.reduce((acc, seg) => acc + seg.ratio, 0)
    expect(sum).toBeCloseTo(1, 6)
    expect(signal.segments.find((s) => s.key === 'normal')?.value).toBe(92)
    expect(signal.segments.find((s) => s.key === 'degraded')?.value).toBe(5)
    expect(signal.segments.find((s) => s.key === 'error')?.value).toBe(3)
  })

  it('★ 没有轮次 ⇒ 空带（不画 0% 的假比例）', () => {
    const signal = buildSignal(overview({ turns: 0 }))
    expect(signal.segments).toEqual([])
    expect(signal.total).toBe(0)
  })

  it('★ 降级 + 错误超过总轮次时正常段记 0（不出现负比例）', () => {
    const signal = buildSignal(overview({ turns: 5, degradedTurns: 4, errorTurns: 3 }))
    const normal = signal.segments.find((s) => s.key === 'normal')
    expect(normal?.value).toBe(0)
    expect(normal?.ratio).toBe(0)
  })

  it('null 总览 ⇒ 空带', () => {
    expect(buildSignal(null).segments).toEqual([])
  })
})

describe('信号带说明', () => {
  it('全部正常时说清楚', () => {
    expect(signalNote(buildSignal(overview()))).toContain('正常完成')
  })

  it('★ 有降级/错误时把分母与数量写出来', () => {
    const note = signalNote(buildSignal(overview({ turns: 100, degradedTurns: 5, errorTurns: 2 })))
    expect(note).toContain('100')
    expect(note).toContain('5')
    expect(note).toContain('2')
  })

  it('没有数据时说明白', () => {
    expect(signalNote(buildSignal(overview({ turns: 0 })))).toContain('还没有轮次数据')
  })
})
