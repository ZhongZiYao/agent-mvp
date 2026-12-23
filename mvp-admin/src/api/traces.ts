import { get } from './http'

/**
 * ★ 站 107：<b>链路追踪</b>的管理 API（跨用户全量）。
 */

/** 一个会话的聚合行。 */
export interface TraceSessionRow {
  sessionId: string
  userId: string
  /** 轮次数。 */
  turns: number
  modelCalls: number
  toolCalls: number
  toolFailures: number
  promptTokens: number
  completionTokens: number
  avgCostMs: number
  lastTime?: string
}

/** 一轮。 */
export interface TraceTurnRow {
  turnId: string
  httpTraceId?: string
  routingSource?: string
  routingIntent?: string
  modelCalls: number
  toolCalls: number
  toolFailures: number
  promptTokens: number
  completionTokens: number
  costMs: number
  classifierMs?: number
  answerLength?: number
  error?: string
  createTime?: string
}

/** 一次工具调用。 */
export interface TraceToolCallRow {
  turnId: string
  toolName: string
  argsDigest?: string
  status?: string
  costMs?: number
  error?: string
  createTime?: string
}

/** 运行列表。 */
export function fetchTraceSessions(
  limit = 20,
  offset = 0,
  userId?: string,
): Promise<{ rows: TraceSessionRow[]; total: number; 口径?: string }> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  if (userId) query.set('userId', userId)
  return get<{ rows: TraceSessionRow[]; total: number; 口径?: string }>(
    `/api/admin/traces?${query.toString()}`,
  )
}

/** 某个会话的详情。 */
export function fetchTraceDetail(sessionId: string): Promise<{
  sessionId: string
  turns: TraceTurnRow[]
  toolCalls: TraceToolCallRow[]
  口径?: string
}> {
  return get(`/api/admin/traces/${encodeURIComponent(sessionId)}`)
}
