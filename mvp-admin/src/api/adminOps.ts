import { get } from './http'

/**
 * ★ 站 101：<b>运营视角的对话数据</b>（会话 / 消息 / 对话链路审计）。
 *
 * <p>★ 这些端点<b>绕过了用户范围过滤</b>（管理员要看跨用户的全量）
 * ⇒ 服务端用 {@code @RequireAdmin} 守住 ⇒ 前端能看到它们 = 你是管理员。</p>
 */

/** 管理台看到的一个会话。 */
export interface AdminSessionRow {
  sessionId: string
  userId: string
  title?: string
  channel?: string
  status?: string
  agentName?: string
  createTime?: string
  updateTime?: string
  /** 轮次数 = 该会话里【用户】消息数。 */
  turns: number
  /** 消息总数（用户 + 助手）。 */
  messages: number
}

/** 一条消息。 */
export interface AdminMessageRow {
  messageId: string
  sessionId: string
  userId: string
  /** USER / ASSISTANT。 */
  role: string
  content: string
  /** 正文是否被截断（★ 隐私保护）。 */
  truncated?: boolean
  finishReason?: string
  promptTokens?: number
  completionTokens?: number
  createTime?: string
}

/** 一条对话链路审计。 */
export interface DialogAuditRow {
  id: number
  traceId?: string
  sessionId?: string
  userId?: string
  action: string
  detail?: string
  truncated?: boolean
  createTime?: string
}

/** 分页结果（带口径说明）。 */
export interface OpsPage<T> {
  rows: T[]
  total: number
  limit: number
  offset: number
  口径?: string
}

/** 会话列表（跨用户）。 */
export function fetchAdminSessions(
  limit = 20,
  offset = 0,
  keyword?: string,
): Promise<OpsPage<AdminSessionRow>> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  if (keyword) query.set('keyword', keyword)
  return get<OpsPage<AdminSessionRow>>(`/api/admin/conversations?${query.toString()}`)
}

/** 某个会话的消息（跨用户，正序）。 */
export function fetchAdminMessages(
  sessionId: string,
  limit = 50,
  offset = 0,
): Promise<OpsPage<AdminMessageRow>> {
  return get<OpsPage<AdminMessageRow>>(
    `/api/admin/conversations/${encodeURIComponent(sessionId)}/messages?limit=${limit}&offset=${offset}`,
  )
}

/** 对话链路审计（跨用户）。 */
export function fetchDialogAudit(
  limit = 20,
  offset = 0,
  action?: string,
  keyword?: string,
): Promise<OpsPage<DialogAuditRow>> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  if (action) query.set('action', action)
  if (keyword) query.set('keyword', keyword)
  return get<OpsPage<DialogAuditRow>>(`/api/admin/audit?${query.toString()}`)
}

/** 已出现过的审计动作类型（给筛选下拉用）。 */
export function fetchAuditActions(): Promise<{ actions: string[]; 口径?: string }> {
  return get<{ actions: string[]; 口径?: string }>('/api/admin/audit/actions')
}
