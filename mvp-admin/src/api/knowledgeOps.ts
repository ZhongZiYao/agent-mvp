import { get, post } from './http'

/**
 * ★ 站 103：<b>知识运营</b>（未命中缺口 → 候选 → 审批 → 发布）。
 *
 * <p>★ 端点早就有了（站 84 那批做的闭环）⇒ 这一站只是把它们<b>摆到界面上</b>。</p>
 */

/** 一个未命中缺口。 */
export interface GapRow {
  id: number
  question: string
  category?: string
  source?: string
  sessionId?: string
  userId?: string
  /** OPEN / CANDIDATED / DISMISSED … */
  status: string
  candidateId?: number
  createTime?: string
}

/** 一个知识候选。 */
export interface CandidateRow {
  id: number
  gapId?: number
  docId?: string
  title?: string
  content?: string
  category?: string
  source?: string
  /** PENDING / APPROVED / REJECTED / PUBLISHED。 */
  status: string
  reviewer?: string
  reviewNote?: string
  createTime?: string
}

/** 缺口列表。 */
export function fetchGaps(status?: string): Promise<GapRow[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : ''
  return get<GapRow[]>(`/api/knowledge/gaps${query}`)
}

/** 候选列表。 */
export function fetchCandidates(status?: string): Promise<CandidateRow[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : ''
  return get<CandidateRow[]>(`/api/knowledge/candidates${query}`)
}

/** 知识飞轮指标。 */
export function fetchFlywheelMetrics(): Promise<Record<string, unknown>> {
  return get<Record<string, unknown>>('/api/knowledge/flywheel/metrics')
}

/** 通过候选（★ 记审核人与备注）。 */
export function approveCandidate(id: number, reviewer: string, note?: string): Promise<unknown> {
  return post(`/api/knowledge/candidates/${id}/approve?reviewer=${encodeURIComponent(reviewer)}`
    + (note ? `&note=${encodeURIComponent(note)}` : ''), {})
}

/** 驳回候选。 */
export function rejectCandidate(id: number, reviewer: string, note?: string): Promise<unknown> {
  return post(`/api/knowledge/candidates/${id}/reject?reviewer=${encodeURIComponent(reviewer)}`
    + (note ? `&note=${encodeURIComponent(note)}` : ''), {})
}

/** 发布候选（⇒ 写入知识库并上线）。 */
export function publishCandidate(id: number): Promise<unknown> {
  return post(`/api/knowledge/candidates/${id}/publish`, {})
}
