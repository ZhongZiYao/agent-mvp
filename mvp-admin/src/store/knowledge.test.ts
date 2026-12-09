import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useKnowledgeStore } from './knowledge'
import type { KnowledgeDocumentVO } from '@/types/api'

/** 造一个文档视图（字段与后端 {@code KnowledgeDocumentVO} 一一对应）。 */
function doc(partial: Partial<KnowledgeDocumentVO> = {}): KnowledgeDocumentVO {
  return {
    docId: 'doc-1',
    docName: 'a.md',
    mimeType: 'text/markdown',
    fileSize: 1024,
    status: 'PENDING',
    blockCount: 0,
    chunkCount: 0,
    lastError: null,
    createdBy: 'admin',
    createTime: '2026-12-09T10:00:00',
    ...partial,
  }
}

/**
 * 文档合并的契约测试。
 *
 * <p><b>为什么合并逻辑要单测</b>：SSE 推来的是<b>单个文档</b>，
 * 前端必须「按 docId 合并」而不是「整表替换」——
 * 整表替换会把「列表接口还没返回的其它文档」抹掉，
 * 现场表现是「刚上传的那条把别的行挤没了」，很难一眼看出。</p>
 */
describe('知识文档合并', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  it('列表为空时合并 ⇒ 插到最前面（后端按创建时间倒序，新文档在最前）', () => {
    const store = useKnowledgeStore()

    store.mergeDocument(doc({ docId: 'doc-1' }))

    expect(store.documents).toHaveLength(1)
    expect(store.documents[0].docId).toBe('doc-1')
  })

  it('已存在 ⇒ 就地替换，且<b>保持原来的位置</b>', () => {
    const store = useKnowledgeStore()
    store.mergeDocument(doc({ docId: 'doc-1' }))
    store.mergeDocument(doc({ docId: 'doc-2' }))

    // 新文档插在最前面（后端按创建时间倒序）⇒ 这里是 [doc-2, doc-1]
    expect(store.documents.map((item) => item.docId)).toEqual(['doc-2', 'doc-1'])

    store.mergeDocument(doc({ docId: 'doc-1', status: 'READY', blockCount: 4, chunkCount: 9 }))

    expect(store.documents).toHaveLength(2)
    // ★ 位置没变（还在第 2 位），只是内容被换掉了
    expect(store.documents.map((item) => item.docId)).toEqual(['doc-2', 'doc-1'])
    expect(store.documents[1].status).toBe('READY')
    expect(store.documents[1].blockCount).toBe(4)
    expect(store.documents[1].chunkCount).toBe(9)
  })

  it('移除文档后不再出现在列表里', () => {
    const store = useKnowledgeStore()
    store.mergeDocument(doc({ docId: 'doc-1' }))
    store.mergeDocument(doc({ docId: 'doc-2' }))

    store.removeDocument('doc-1')

    expect(store.documents.map((item) => item.docId)).toEqual(['doc-2'])
  })

  it('统计条按列表聚合（文档数 / 规则数 / 分块数 / 待处理 / 失败）', () => {
    const store = useKnowledgeStore()
    store.mergeDocument(doc({ docId: 'doc-1', status: 'READY', blockCount: 3, chunkCount: 7 }))
    store.mergeDocument(doc({ docId: 'doc-2', status: 'PENDING', blockCount: 0, chunkCount: 0 }))
    store.mergeDocument(doc({ docId: 'doc-3', status: 'FAILED', blockCount: 1, chunkCount: 2 }))

    expect(store.stats.total).toBe(3)
    expect(store.stats.blocks).toBe(4)
    expect(store.stats.chunks).toBe(9)
    expect(store.stats.pending).toBe(1)
    expect(store.stats.failed).toBe(1)
  })
})
