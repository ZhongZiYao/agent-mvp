import { describe, expect, it } from 'vitest'
import { flattenMetrics, formatValue } from './flywheel'

/**
 * ★ 站 103：飞轮指标的摊平口径。
 *
 * <p>★ 钉的是两件事：比率要显示成百分比（0.35 ⇒ 35.0%）、口径说明不占指标位
 * （它是说明，不是数字）。</p>
 */
describe('飞轮指标', () => {
  it('把嵌套结构摊平成一行一个指标', () => {
    const cells = flattenMetrics({
      windowDays: 7,
      candidates: { total: 10, pending: 4, publishRate: 0.5, 口径: '发布率 = …' },
    })

    expect(cells.map((cell) => cell.key)).toEqual(['total', 'pending', 'publishRate'])
    expect(cells[0].group).toBe('candidates')
  })

  it('★ 比率显示成百分比', () => {
    expect(formatValue('publishRate', 0.35)).toBe('35.0%')
    expect(formatValue('total', 10)).toBe('10')
  })

  it('★ 口径说明不进指标位（它是说明不是数字）', () => {
    const cells = flattenMetrics({ candidates: { total: 1, 口径: '分母只算已复评的' } })

    expect(cells.map((cell) => cell.key)).toEqual(['total'])
    expect(cells[0].note).toContain('分母')
  })

  it('空输入返回空列表', () => {
    expect(flattenMetrics(null)).toEqual([])
    expect(flattenMetrics({})).toEqual([])
  })
})
