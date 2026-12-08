import { get, request } from './http'
import type { HistoryMessage } from './session'

/**
 * 会话 API —— <b>站 11 阶段 B</b>。
 *
 * <p><b>⚠️ 没有「创建会话」接口</b>（刻意）：会话在第一条消息到达时由后端创建，
 * 前端把「新的空对话窗口」表示成 {@code currentSessionId = null}。
 * 这样侧栏永远不会出现一堆空会话，重复点「新建对话」也不会产生垃圾数据。</p>
 */

/** 会话列表项 —— 对应后端 {@code ConversationController.ConversationVO}。 */
export interface ConversationSummary {
  sessionId: string
  title: string
  status: string
  createdAtMs: number | null
  /** 最近活跃时间 —— 侧栏按它分组（今天/昨天/7 天内/更早）。 */
  lastTimeMs: number | null
}

/** 历史一页 —— 与后端 {@code ChatSessionService.HistoryPage} 同形。 */
export interface ConversationHistory {
  sessionId: string
  messages: HistoryMessage[]
  hasMore: boolean
  nextCursor: number | null
}

/** 当前用户的会话列表（最近活跃倒序）。 */
export async function listConversations(limit?: number): Promise<ConversationSummary[]> {
  const query = limit === undefined ? '' : `?limit=${limit}`
  return get<ConversationSummary[]>(`/api/conversations${query}`)
}

/** 某个会话的历史消息（游标翻页）。 */
export async function conversationHistory(
  sessionId: string,
  beforeId?: number,
): Promise<ConversationHistory> {
  const query = beforeId === undefined ? '' : `?beforeId=${beforeId}`
  return get<ConversationHistory>(
    `/api/conversations/${encodeURIComponent(sessionId)}/messages${query}`,
  )
}

/** 关闭会话（软删：后端把 status 置 CLOSED）。 */
export async function deleteConversation(sessionId: string): Promise<void> {
  return request<void>(`/api/conversations/${encodeURIComponent(sessionId)}`, {
    method: 'DELETE',
  })
}
