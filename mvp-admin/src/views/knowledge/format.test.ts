import { describe, expect, it } from 'vitest'
import { enabledHint, fmtTime, operationLabel, summarize } from './format'

/**
 * ★ 站 100：块纠错台的展示口径。
 *
 * <p>★ 这些是「页面上怎么读这个数」的部分 —— 出错时<b>页面不会报错</b>，
 * 只会让人读错一个数。</p>
 */
describe('块操作类型', () => {
  it('五种操作都有中文说法', () => {
    expect(operationLabel('CREATE')).toBe('新增')
    expect(operationLabel('UPDATE')).toBe('修改')
    expect(operationLabel('DELETE')).toBe('删除')
    expect(operationLabel('ENABLE')).toBe('启用')
    expect(operationLabel('DISABLE')).toBe('停用')
  })

  it('未知类型原样返回（不猜）', () => {
    expect(operationLabel('REINDEX')).toBe('REINDEX')
    expect(operationLabel('')).toBe('未知')
    expect(operationLabel(null)).toBe('未知')
  })
})

describe('时间显示', () => {
  it('显示到分钟', () => {
    expect(fmtTime('2026-12-23T14:30:00')).toBe('12-23 14:30')
  })

  it('★ 空值与坏值都显示占位符（不显示 Invalid Date）', () => {
    expect(fmtTime(null)).toBe('—')
    expect(fmtTime('')).toBe('—')
    expect(fmtTime('not-a-date')).toBe('—')
  })
})

describe('摘要', () => {
  it('短文本原样返回', () => {
    expect(summarize('退款时效 7 天')).toBe('退款时效 7 天')
  })

  it('★ 长文本压成一行并补省略号', () => {
    const long = 'x'.repeat(200)
    const out = summarize(long, 60)
    expect(out.length).toBe(61)
    expect(out.endsWith('…')).toBe(true)
  })

  it('★ 换行与多余空白压成空格（列表里要一行）', () => {
    expect(summarize('第一行\n第二行\n\n第三行')).toBe('第一行 第二行 第三行')
  })

  it('空内容返回空串', () => {
    expect(summarize(null)).toBe('')
  })
})

describe('启停提示', () => {
  it('★ 停用时要说清「不进召回」（否则运营以为还在生效）', () => {
    expect(enabledHint(0)).toContain('不进入召回')
    expect(enabledHint(1)).toContain('停用')
  })
})
