import { get, post } from './http'
import { setAuth, type AuthUser } from './auth'
import type { AuthReply, MeReply } from '@/types/api'

/**
 * 鉴权 API —— <b>所有请求都走 {@link ./http} 的统一出入口</b>。
 *
 * <p>这样 401 处理、token 注入只有一处逻辑。</p>
 */

/**
 * 登录。
 *
 * <p>★ 响应里带 {@code role} —— 前端据此决定「显不显示知识库入口」。
 * <b>但真正的门在服务端</b>（{@code @RequireAdmin}）：
 * 前端隐藏入口只是「别给普通用户看入口」，不是权限控制。</p>
 */
export async function login(username: string, password: string): Promise<AuthUser> {
  const reply = await post<AuthReply>('/api/auth/login', { username, password })
  return persist(reply)
}

/** 当前登录用户（启动时校验本地 token 是否还有效）。 */
export async function me(): Promise<MeReply> {
  return get<MeReply>('/api/auth/me')
}

/**
 * 登出 —— <b>让服务端令牌失效</b>。
 *
 * <p>★ 不只是「前端删掉本地 token」：服务端会把 epoch 加一，
 * 该用户所有设备上的旧令牌立即失效。</p>
 */
export async function logout(): Promise<void> {
  try {
    await post<void>('/api/auth/logout', {})
  } catch {
    // 登出失败（网络问题/令牌已失效）也要清本地 —— 否则用户卡在「登不出去」
  }
}

/** 把鉴权响应落到本地存储。 */
function persist(reply: AuthReply): AuthUser {
  const user: AuthUser = {
    userId: reply.userId,
    username: reply.username,
    nickname: reply.nickname,
    // ⚠️ 兜底成 USER：老后端没返回 role 时，宁可少给权限
    role: reply.role || 'USER',
  }
  setAuth(reply.token, user)
  return user
}
