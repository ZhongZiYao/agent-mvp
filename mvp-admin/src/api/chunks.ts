import { del, get, patch, post, put } from './http'

/**
 * ★ 站 100：<b>块级纠错</b>的 API。
 *
 * <p>★ 知识库原本是「上传 → 自动切块 → 只读产物」；
 * 这一层让运营能<b>改 / 停 / 加 / 删</b>单个块，并留下可回滚的痕迹。</p>
 */

/** 管理台看到的一个块。 */
export interface ChunkRow {
  id: number
  docId: string
  chunkIndex: number
  title?: string
  content: string
  category?: string
  source?: string
  outlinePath?: string
  contentHash?: string
  /** 1 = 启用 / 0 = 停用（停用的块不进召回）。 */
  enabled: number
  charCount: number
  updateTime?: string
}

/** 一条块变更日志。 */
export interface ChunkLogRow {
  id: number
  docId: string
  chunkId?: number
  chunkIndex?: number
  operation: string
  operator?: string
  title?: string
  beforeContent?: string
  afterContent?: string
  summary?: string
  createTime?: string
}

/** 块变更日志分页结果。 */
export interface ChunkLogPage {
  rows: ChunkLogRow[]
  total: number
  limit: number
  offset: number
  口径?: string
}

/** 某个文档的块列表。 */
export function fetchChunks(docId: string): Promise<ChunkRow[]> {
  return get<ChunkRow[]>(`/api/knowledge/documents/${encodeURIComponent(docId)}/chunks`)
}

/** 块变更日志（分页）。 */
export function fetchChunkLogs(docId: string, limit = 20, offset = 0): Promise<ChunkLogPage> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  return get<ChunkLogPage>(
    `/api/knowledge/documents/${encodeURIComponent(docId)}/chunk-logs?${query.toString()}`,
  )
}

/** 手工新增一个块。 */
export function createChunk(
  docId: string,
  payload: { title?: string; content: string; category?: string },
): Promise<ChunkRow> {
  return post<ChunkRow>(`/api/knowledge/documents/${encodeURIComponent(docId)}/chunks`, payload)
}

/** 改一个块（正文 / 标题 / 分类）。 */
export function updateChunk(
  chunkId: number,
  payload: { title?: string; content: string; category?: string },
): Promise<ChunkRow> {
  return put<ChunkRow>(`/api/knowledge/chunks/${chunkId}`, payload)
}

/** 删一个块。 */
export function deleteChunk(chunkId: number): Promise<{ ok: boolean }> {
  return del<{ ok: boolean }>(`/api/knowledge/chunks/${chunkId}`)
}

/** 启用 / 停用一个块。 */
export function setChunkEnabled(chunkId: number, enabled: boolean): Promise<ChunkRow> {
  return patch<ChunkRow>(
    `/api/knowledge/chunks/${chunkId}/enabled?value=${enabled ? 'true' : 'false'}`,
    {},
  )
}
