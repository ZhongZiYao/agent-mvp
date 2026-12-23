import { del, get, patch, post, postForm } from './http'
import type {
  KnowledgeDocumentVO,
  KnowledgeDeleteOutcome,
  KnowledgePreview,
  KnowledgeChunk,
} from '@/types/api'

/**
 * 知识库管理 API —— <b>全部走 {@link ./http} 的统一出入口</b>。
 *
 * <p>这样 401 处理、token 注入只有一处逻辑。</p>
 */

/** 重新切块的模式。 */
export type ReindexMode = 'async' | 'sync'

/**
 * 文档列表。
 *
 * @param limit 后端默认 50、上限 200
 */
export function listDocuments(limit = 50): Promise<KnowledgeDocumentVO[]> {
  return get<KnowledgeDocumentVO[]>(`/api/knowledge/documents?limit=${limit}`)
}

/** 文档详情。 */
export function getDocument(docId: string): Promise<KnowledgeDocumentVO> {
  return get<KnowledgeDocumentVO>(`/api/knowledge/documents/${encodeURIComponent(docId)}`)
}

/**
 * 上传文档（multipart/form-data）。
 *
 * <p>⚠️ <b>字段名必须是 {@code file}</b> —— 后端
 * {@code @RequestParam("file") MultipartFile file} 是按名字取的。
 * {@code category} 可选（文档里没声明分类时用它）。</p>
 */
export function uploadDocument(form: FormData): Promise<KnowledgeDocumentVO> {
  return postForm<KnowledgeDocumentVO>('/api/knowledge/documents', form)
}

/**
 * 重新切块（重建索引）。
 *
 * @param mode {@code async}（发 MQ，默认）/ {@code sync}（当前线程当场做）
 */
export function reindexDocument(
  docId: string,
  mode: ReindexMode,
): Promise<KnowledgeDocumentVO> {
  return post<KnowledgeDocumentVO>(
    `/api/knowledge/documents/${encodeURIComponent(docId)}/reindex?mode=${mode}`,
    {},
  )
}

/**
 * 删除文档（连带块行、向量分块与原始文件）。
 *
 * ★ 站 35：返回值带「原文件有没有真的删掉」——
 * 对象存储不可用时文件会残留，管理台必须把这件事告诉管理员（而不是只显示「已移除」）。
 */
export function deleteDocument(docId: string): Promise<KnowledgeDeleteOutcome> {
  return del<KnowledgeDeleteOutcome>(`/api/knowledge/documents/${encodeURIComponent(docId)}`)
}

/** 预览原文。 */
export function previewDocument(docId: string): Promise<KnowledgePreview> {
  return get<KnowledgePreview>(
    `/api/knowledge/documents/${encodeURIComponent(docId)}/preview`,
  )
}

/** 文档切出的块（★ 站 30：块，不是「规则行」）。 */
export function listChunks(docId: string): Promise<KnowledgeChunk[]> {
  return get<KnowledgeChunk[]>(
    `/api/knowledge/documents/${encodeURIComponent(docId)}/chunks`,
  )
}

/**
 * ★ 站 102：文档级启停 / 块批量启停 / 跨文档搜索。
 */

/** 文档级启停（整篇下架或恢复；★ 作用于该文档的所有块）。 */
export function setDocumentEnabled(
  docId: string,
  enabled: boolean,
): Promise<{ ok: boolean; docId: string; enabled: number }> {
  return patch<{ ok: boolean; docId: string; enabled: number }>(
    `/api/knowledge/documents/${encodeURIComponent(docId)}/enabled?value=${enabled ? 'true' : 'false'}`,
    {},
  )
}

/** 块批量启停（逐块记日志与审计）。 */
export function batchSetChunksEnabled(
  chunkIds: number[],
  enabled: boolean,
): Promise<{ ok: boolean; affected: number }> {
  return patch<{ ok: boolean; affected: number }>('/api/knowledge/chunks/enabled', {
    chunkIds,
    value: enabled,
  })
}

/** 跨文档搜索（★ 只搜启用中的文档）。 */
export function searchDocuments(
  keyword: string,
  limit = 20,
): Promise<{ rows: KnowledgeDocumentVO[]; limit: number; 口径?: string }> {
  const query = new URLSearchParams({ keyword, limit: String(limit) })
  return get<{ rows: KnowledgeDocumentVO[]; limit: number; 口径?: string }>(
    `/api/knowledge/documents/search?${query.toString()}`,
  )
}
