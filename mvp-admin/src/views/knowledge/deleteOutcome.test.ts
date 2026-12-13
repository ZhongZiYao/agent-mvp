import { describe, expect, it } from 'vitest'
import { describeDeleteOutcome } from './deleteOutcome'

/**
 * ★ 站 35：删除结果 ⇒ 管理台提示的**语义门禁**。
 *
 * <p>★ 为什么这条重要：「DB 删了」与「原文件删了」是<b>两笔账</b>。
 * 若把「文件没删掉」显示成「已移除」，管理员就以为清干净了 ⇒
 * 对象存储里的残留永远没人管（站 35 实测：桶里躺着 6 个无主对象）。</p>
 */
describe('删除结果的提示', () => {
  it('原文件已清理 ⇒ 成功提示', () => {
    const out = describeDeleteOutcome({
      docId: 'doc-x',
      objectCleaned: true,
      warning: null,
    })
    expect(out.type).toBe('success')
    expect(out.message).toBe('已移除')
  })

  it('原文件没清理 ⇒ 告警，并带上后端给的说明', () => {
    const out = describeDeleteOutcome({
      docId: 'doc-x',
      objectCleaned: false,
      warning: '文档已删除，但原文件清理失败（对象存储不可用）：连接超时；需运维手工清理对象：minio://b/k',
    })
    expect(out.type).toBe('warning')
    expect(out.message).toContain('对象存储不可用')
    expect(out.message).toContain('minio://b/k')
  })

  it('原文件没清理但后端没给说明 ⇒ 也要有告警（不能退回「已移除」）', () => {
    const out = describeDeleteOutcome({
      docId: 'doc-x',
      objectCleaned: false,
      warning: null,
    })
    expect(out.type).toBe('warning')
    expect(out.message).toContain('原文件清理失败')
  })

  it('结果缺失 ⇒ 按成功处理（老后端没有这个字段时不能报错）', () => {
    const out = describeDeleteOutcome(undefined)
    expect(out.type).toBe('success')
  })
})
