import { describe, expect, it } from 'vitest'
import { buildKpiCards, formatMs, formatPct, resolutionHint } from './metrics'
import type { DashboardOverview } from '@/types/api'

/**
 * ★ 站 97：看板展示口径的契约测试。
 *
 * <p>★ 钉的是「这个数怎么读」：分母是什么、空值怎么显示、
 * 百分比怎么算 ⇒ 这些一旦错了，看板上的数字会被误读，
 * 而且<b>看板上不会有任何报错</b>。</p>
 */

function overview(overrides: Partial<DashboardOverview> = {}): DashboardOverview {
  return {
    turns: 300,
    sessions: 30,
    avgCostMs: 8000,
    avgTokens: 9000,
    avgToolCalls: 1.8,
    toolCalls: 540,
    toolFailures: 9,
    toolFailureRate: 9 / 540,
    degradedTurns: 10,
    degradeRate: 10 / 300,
    errorTurns: 0,
    avgClassifierMs: 1200,
    avgClassifierTokens: 400,
    classifierShare: 0.15,
    resolution: 1 / 300,
    口径: '测试口径',
    ...overrides,
  }
}

describe('看板口径', () => {
  it('毫秒：过千转成秒，空值显示占位符', () => {
    expect(formatMs(8000)).toBe('8.0 秒')
    expect(formatMs(120)).toBe('120 毫秒')
    expect(formatMs(null)).toBe('—')
    expect(formatMs(undefined)).toBe('—')
  })

  it('百分比：一位小数', () => {
    expect(formatPct(0.15)).toBe('15.0%')
    expect(formatPct(0)).toBe('0.0%')
  })

  it('★ 每个 KPI 的副标题都写清了分母（★ 站81 的纪律：数字必须带口径）', () => {
    const cards = buildKpiCards(overview())

    expect(cards).toHaveLength(6)
    const toolCard = cards.find((c) => c.label === '工具调用 / 轮')!
    expect(toolCard.sub).toContain('失败 ÷ 全部调用')
    const degradeCard = cards.find((c) => c.label === '分类降级率')!
    expect(degradeCard.sub).toContain('降级 ÷ 全部轮次')
  })

  it('★ 分辨率提示必须说明「小于它的差异不可解释」', () => {
    const hint = resolutionHint(overview())

    expect(hint).toContain('0.3%')
    expect(hint).toContain('不可解释')
  })

  it('没有轮次时不编造分辨率', () => {
    expect(resolutionHint(overview({ turns: 0, resolution: 0 }))).toContain('还没有轮次数据')
  })
})
