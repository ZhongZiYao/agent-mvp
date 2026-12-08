import { describe, expect, it } from 'vitest'
import { parseMarkdown, parseInline } from './markdown'

/**
 * 站 17：Markdown 解析器的测试。
 *
 * <p><b>为什么值得单测</b>：渲染层一旦解析错，界面就是「看起来像 Markdown 但全是
 * 原始符号」——**不报错、只是难看**。这类问题只能靠断言钉住。</p>
 */
describe('parseMarkdown', () => {
  it('段落按空行切分', () => {
    const blocks = parseMarkdown('第一段。\n\n第二段。')
    expect(blocks.length).toBe(2)
    expect(blocks[0].type).toBe('paragraph')
  })

  it('无序列表：连续的行合成一个列表块', () => {
    const blocks = parseMarkdown('- 甲：已发货\n- 乙：待付款')
    expect(blocks.length).toBe(1)
    expect(blocks[0].type).toBe('bullet')
    if (blocks[0].type === 'bullet') {
      expect(blocks[0].items.length).toBe(2)
      expect(blocks[0].items[0][0].text).toBe('甲：已发货')
    }
  })

  it('有序列表：去掉序号前缀', () => {
    const blocks = parseMarkdown('1. 第一步\n2. 第二步')
    expect(blocks[0].type).toBe('ordered')
    if (blocks[0].type === 'ordered') {
      expect(blocks[0].items[0][0].text).toBe('第一步')
    }
  })

  it('GFM 表格：表头 + 分隔行 + 数据行', () => {
    const blocks = parseMarkdown('| 订单号 | 状态 |\n|---|---|\n| SO1 | 已发货 |')
    expect(blocks.length).toBe(1)
    expect(blocks[0].type).toBe('table')
    if (blocks[0].type === 'table') {
      expect(blocks[0].head.length).toBe(2)
      expect(blocks[0].head[0][0].text).toBe('订单号')
      expect(blocks[0].rows.length).toBe(1)
      expect(blocks[0].rows[0][1][0].text).toBe('已发货')
    }
  })

  it('标题：# 记一级', () => {
    const blocks = parseMarkdown('## 小标题\n正文')
    expect(blocks[0].type).toBe('heading')
    if (blocks[0].type === 'heading') {
      expect(blocks[0].level).toBe(2)
      expect(blocks[0].runs[0].text).toBe('小标题')
    }
  })

  it('围栏代码块：内容原样保留，不解析里面的星号', () => {
    const blocks = parseMarkdown('```java\nString a = "**not bold**";\n```')
    expect(blocks[0].type).toBe('code')
    if (blocks[0].type === 'code') {
      expect(blocks[0].text).toBe('String a = "**not bold**";')
    }
  })

  it('段落里的换行保留（模型常用换行分隔结论与补充）', () => {
    const blocks = parseMarkdown('结论在这里。\n补充说明在下一行。')
    expect(blocks.length).toBe(1)
    expect(blocks[0].type).toBe('paragraph')
    if (blocks[0].type === 'paragraph') {
      expect(blocks[0].runs.map((r) => r.text).join('')).toContain('\n')
    }
  })

  it('空文本返回空数组（不留空块）', () => {
    expect(parseMarkdown('')).toEqual([])
    expect(parseMarkdown('\n\n  \n')).toEqual([])
  })

  it('★ 不做 HTML 转义 —— 因为渲染端不用 v-html（没有注入面）', () => {
    const blocks = parseMarkdown('<script>alert(1)</script>')
    expect(blocks[0].type).toBe('paragraph')
    if (blocks[0].type === 'paragraph') {
      // 文本原样带出来，但它是【文本节点】，模板里不会被当 HTML 解析
      expect(blocks[0].runs.map((r) => r.text).join('')).toContain('<script>')
    }
  })
})

describe('parseInline', () => {
  it('加粗、斜体、行内代码', () => {
    expect(parseInline('**粗**')).toEqual([{ text: '粗', bold: true, italic: undefined }])
    expect(parseInline('*斜*')).toEqual([{ text: '斜', bold: undefined, italic: true }])
    expect(parseInline('`code`')).toEqual([{ text: 'code', code: true }])
  })

  it('行内代码里的星号不被当成强调', () => {
    const runs = parseInline('`**不是粗体**`')
    expect(runs.length).toBe(1)
    expect(runs[0].code).toBe(true)
    expect(runs[0].text).toBe('**不是粗体**')
  })

  it('普通文本原样保留', () => {
    expect(parseInline('订单 SO202611250001 已发货')).toEqual([
      { text: '订单 SO202611250001 已发货' },
    ])
  })
})
