import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as knowledgeApi from '@/api/knowledge'
import { connectKnowledgeStream, type StreamStatus } from '@/api/knowledgeStream'
import type { KnowledgeDocumentVO } from '@/types/api'

/**
 * 知识库状态 —— <b>文档列表 + 状态流</b>。
 *
 * <h3>★ 状态刷新靠 SSE，不靠轮询</h3>
 * <p>上传后文档要经历「待切块 → 就绪 / 失败」，
 * <b>这个过程是异步的</b>（后端发 MQ，消费端解析 + 抽规则 + 建索引）。
 * 轮询的问题是「没必要的请求 × 间隔 × 文档数」；
 * 后端提供了 {@code GET /api/knowledge/stream}，直接订阅即可。</p>
 *
 * <h3>★ 合并而不是替换</h3>
 * <p>SSE 推来的是<b>单个文档</b>（{@code KnowledgeDocumentVO}），
 * 所以按 {@code docId} 合并进列表 ——
 * <b>不能整表替换</b>：那会把「列表接口还没返回的其它文档」抹掉。</p>
 */
export const useKnowledgeStore = defineStore('knowledge', () => {
  const documents = ref<KnowledgeDocumentVO[]>([])
  const loading = ref(false)
  const error = ref('')

  /** SSE 连接状态（顶栏据此显示「后端状态提示」）。 */
  const streamStatus = ref<StreamStatus>('idle')
  /** 连接状态的补充说明（如「3 秒后重连」）。 */
  const streamDetail = ref('')

  /** 当前流的取消句柄（幂等：重复 startStream 不会开两条流）。 */
  let controller: AbortController | null = null

  /** 统计条 —— 由列表聚合。 */
  const stats = computed(() => {
    // ★ 站 30：「规则」这个概念没了 ⇒ 统计的是【块】
    let blocks = 0
    let chunks = 0
    let pending = 0
    let failed = 0
    for (const doc of documents.value) {
      blocks += doc.blockCount ?? 0
      chunks += doc.chunkCount ?? 0
      if (doc.status === 'PENDING') {
        pending += 1
      } else if (doc.status === 'FAILED') {
        failed += 1
      }
    }
    return {
      total: documents.value.length,
      blocks,
      chunks,
      pending,
      failed,
    }
  })

  /** 拉一次列表。 */
  async function loadDocuments(): Promise<void> {
    loading.value = true
    error.value = ''
    try {
      documents.value = await knowledgeApi.listDocuments(50)
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
    } finally {
      loading.value = false
    }
  }

  /**
   * 按 docId 合并一个文档。
   *
   * <p>已存在 ⇒ 就地替换（保留列表里的位置）；
   * 不存在 ⇒ 插到最前面（后端按创建时间倒序，新文档在最前）。</p>
   */
  function mergeDocument(doc: KnowledgeDocumentVO): void {
    const index = documents.value.findIndex((item) => item.docId === doc.docId)
    if (index === -1) {
      documents.value = [doc, ...documents.value]
      return
    }
    const merged = { ...documents.value[index], ...doc }
    const next = documents.value.slice()
    next.splice(index, 1, merged)
    documents.value = next
  }

  /**
   * ★ 站 39：整表替换（收到【全量快照】时调用）。
   *
   * <p>为什么要有它：批量上传时 SSE 可能被打断（并发 send 把连接写坏），
   * 断线窗口内的状态变化就丢了 ⇒ 「数据库里 READY、界面还显示待处理」。
   * ⇒ 快照一帧 ⇒ 真相一次到位 ⇒ 不用手动刷新。</p>
   */
  function replaceDocuments(docs: KnowledgeDocumentVO[]): void {
    documents.value = [...docs]
  }

  /**
   * ★ 站 39：静默对账（不转 loading、不清错误）。
   *
   * <p>用在「流刚连上」的时刻：快照帧可能因为竞态早于/晚于某些事件到达，
   * 再主动拉一次列表 ⇒ 兜底。</p>
   */
  async function syncDocuments(): Promise<void> {
    try {
      documents.value = await knowledgeApi.listDocuments(50)
    } catch {
      // 静默失败：SSE 的快照帧已经是权威值，这里只是兜底
    }
  }

  /** 移除一个文档（删除成功后调用）。 */
  function removeDocument(docId: string): void {
    documents.value = documents.value.filter((item) => item.docId !== docId)
  }

  /**
   * 订阅状态流。
   *
   * <p>幂等：已在连接时直接返回（否则切页来回会开出多条流 ⇒ 事件翻倍）。</p>
   */
  async function startStream(): Promise<void> {
    if (controller) {
      return
    }
    const abort = new AbortController()
    controller = abort
    try {
      await connectKnowledgeStream({
        signal: abort.signal,
        onEvent: (event) => {
          if (event.type === 'document') {
            mergeDocument(event.document)
          } else if (event.type === 'snapshot') {
            // ★ 站 39：快照 ⇒ 整表替换（把断线期间丢的事件补回来）
            replaceDocuments(event.documents)
          }
        },
        onStatus: (status, detail) => {
          streamStatus.value = status
          streamDetail.value = detail ?? ''
          // ★ 站 39：流刚连上 ⇒ 静默对一次账（兜底：快照帧与事件到达有竞态时也不怕）
          if (status === 'open') {
            void syncDocuments()
          }
        },
      })
    } catch {
      // 401 / 403 已由底层处理（清 token + 派发事件 / 抛 ForbiddenError）
    } finally {
      if (controller === abort) {
        controller = null
      }
    }
  }

  /** 断开状态流（页面卸载时调用）。 */
  function stopStream(): void {
    controller?.abort()
    controller = null
  }

  /** 清空（登出时调用）。 */
  function reset(): void {
    stopStream()
    documents.value = []
    error.value = ''
    streamStatus.value = 'idle'
    streamDetail.value = ''
  }

  return {
    documents,
    loading,
    error,
    stats,
    streamStatus,
    streamDetail,
    loadDocuments,
    syncDocuments,
    mergeDocument,
    replaceDocuments,
    removeDocument,
    startStream,
    stopStream,
    reset,
  }
})
