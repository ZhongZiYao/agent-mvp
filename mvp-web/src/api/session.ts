import { get, post } from './http'
import type { AuthUser } from './auth'
import { setAuth } from './auth'

/**
 * 鉴权与会话 API。
 *
 * <p><b>所有请求都走 {@link ./http} 的统一出入口</b> ——
 * 那样 401 处理、token 注入只有一处逻辑（站 4/站 6 的「能力只接在一条路上」教训）。</p>
 */

/** 登录/注册响应。 */
export interface AuthReply {
  userId: string
  username: string
  nickname?: string
  token: string
  expireSeconds: number
}

/** 注册。 */
export async function register(
  username: string,
  password: string,
  nickname?: string,
): Promise<AuthUser> {
  const reply = await post<AuthReply>('/api/auth/register', { username, password, nickname })
  return persist(reply)
}

/** 登录。 */
export async function login(username: string, password: string): Promise<AuthUser> {
  const reply = await post<AuthReply>('/api/auth/login', { username, password })
  return persist(reply)
}

/** 当前登录用户（用于启动时校验本地 token 是否还有效）。 */
export async function me(): Promise<AuthUser> {
  return get<AuthUser>('/api/auth/me')
}

/**
 * 登出 —— <b>让服务端令牌失效</b>。
 *
 * <p>★ 不只是清本地 token：服务端会把 epoch 加一，
 * <b>该用户所有设备上的旧令牌立即失效</b>。</p>
 */
export async function logout(): Promise<void> {
  try {
    await post<void>('/api/auth/logout', {})
  } catch {
    // 登出失败（网络问题/令牌已失效）也要清本地 —— 否则用户卡在「登不出去」
  }
}

/** 一条历史消息。 */
export interface HistoryMessage {
  id: number
  messageId: string
  sessionId: string
  userId: string
  role: string
  content: string
  finishReason?: string | null
  createdAtMs?: number | null
}

/** 会话历史（游标翻页）。 */
export interface SessionHistory {
  sessionId: string
  messages: HistoryMessage[]
  hasMore: boolean
  nextCursor: number | null
}

/**
 * 查会话历史。
 *
 * @param sessionId 会话号
 * @param beforeId  游标：取比它更早的消息；不传取最新一页
 */
export async function history(sessionId: string, beforeId?: number): Promise<SessionHistory> {
  const query = beforeId === undefined ? '' : `?beforeId=${beforeId}`
  return get<SessionHistory>(`/api/sessions/${encodeURIComponent(sessionId)}/messages${query}`)
}

/** 把鉴权响应落到本地存储。 */
function persist(reply: AuthReply): AuthUser {
  const user: AuthUser = {
    userId: reply.userId,
    username: reply.username,
    nickname: reply.nickname,
  }
  setAuth(reply.token, user)
  return user
}
