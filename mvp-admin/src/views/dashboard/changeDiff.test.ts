import { describe, expect, it } from 'vitest'
import { fieldLabel, parseDiff, valueText } from './changeDiff'

/**
 * ★ 站 100：审计差异的解析。
 *
 * <p>★ 解析失败必须<b>降级成空</b>而不是抛异常 ——
 * 审计详情是锦上添花，解析不了不该让整页白屏。</p>
 */
describe('差异解析', () => {
  it('解析出字段、变更前、变更后', () => {
    const rows = parseDiff('[{"field":"/content","before":"7 天","after":"15 天"}]')
    expect(rows).toHaveLength(1)
    expect(rows[0].field).toBe('/content')
    expect(rows[0].before).toBe('7 天')
    expect(rows[0].after).toBe('15 天')
  })

  it('★ 坏 JSON 降级成空（不抛）', () => {
    expect(parseDiff('{不是 JSON')).toEqual([])
  })

  it('★ 不是数组降级成空', () => {
    expect(parseDiff('{"field":"/content"}')).toEqual([])
  })

  it('空值与 null 都是空列表', () => {
    expect(parseDiff(null)).toEqual([])
    expect(parseDiff('')).toEqual([])
  })

  it('缺 field 的项被丢掉', () => {
    expect(parseDiff('[{"before":"a","after":"b"}]')).toEqual([])
  })
})

describe('字段路径与取值', () => {
  it('路径转成可读标签', () => {
    expect(fieldLabel('/content')).toBe('content')
    expect(fieldLabel('/metadata/source')).toBe('metadata · source')
    expect(fieldLabel('')).toBe('')
  })

  it('取值转成可读文本', () => {
    expect(valueText('abc')).toBe('abc')
    expect(valueText(null)).toBe('（空）')
    expect(valueText(undefined)).toBe('（空）')
    expect(valueText(7)).toBe('7')
  })
})
