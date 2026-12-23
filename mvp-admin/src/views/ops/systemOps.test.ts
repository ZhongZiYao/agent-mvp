import { describe, expect, it } from 'vitest'
import { toFields } from '@/api/systemOps'

/**
 * ★ 站 105：总览字段的摊平（★ 脱敏字段要能一眼认出来）。
 */
describe('总览字段', () => {
  it('按对象键序摊平', () => {
    const fields = toFields({ provider: 'minimax', model: 'M3' })

    expect(fields.map((field) => field.key)).toEqual(['provider', 'model'])
    expect(fields[0].value).toBe('minimax')
  })

  it('★ 含 key 的字段标成敏感（页面要区别显示）', () => {
    const fields = toFields({ apiKey: '已配置' })

    expect(fields[0].secret).toBe(true)
  })

  it('空值显示占位符', () => {
    const fields = toFields({ baseUrl: null })

    expect(fields[0].value).toBe('—')
  })
})
