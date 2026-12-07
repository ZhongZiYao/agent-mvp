/**
 * 登录态存取 —— <b>前端唯一碰 token 的地方</b>。
 *
 * <h3>为什么单独一个模块</h3>
 * <p>token 散落在各处读写，迟早出现「登出了但某个请求还带着旧 token」或
 * 「token 过期了没人清」。收口到这里之后，<b>「什么时候清」只有一处逻辑</b>。</p>
 *
 * <h3>⚠️ 用 localStorage 的取舍</h3>
 * <ul>
 *   <li><b>选它</b>：跨标签页共享、刷新不丢、实现简单；</li>
 *   <li><b>代价</b>：<b>可被 XSS 脚本读取</b>（cookie + httpOnly 更安全，但需要后端配合且跨域更复杂）。</li>
 * </ul>
 * <p>本项目是 demo，且对话内容不涉及支付等高敏操作 —— 用 localStorage 可以接受。
 * <b>真要做生产级</b>：改 httpOnly cookie + CSRF token。</p>
 *
 * <h3>★ 401 怎么处理</h3>
 * <p>不是「悄悄清 token」——那会让用户看到「莫名其妙被登出」。
 * 正确做法：<b>清 token + 通知上层跳登录页 + 保留当前路径以便登录后跳回</b>。</p>
 */

const TOKEN_KEY = 'mvp.auth.token'
const USER_KEY = 'mvp.auth.user'

/** 当前登录用户（前端展示用）。 */
export interface AuthUser {
  userId: string
  username: string
  nickname?: string
}

/** 读取 token。 */
export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY)
  } catch {
    // 隐私模式下 localStorage 可能抛异常 —— 当作未登录
    return null
  }
}

/** 写入 token 与用户信息。 */
export function setAuth(token: string, user: AuthUser): void {
  try {
    localStorage.setItem(TOKEN_KEY, token)
    localStorage.setItem(USER_KEY, JSON.stringify(user))
  } catch {
    // 写不进去（配额满 / 隐私模式）—— 不阻断登录，只是不持久化
  }
}

/** 读取缓存的用户信息。 */
export function getAuthUser(): AuthUser | null {
  try {
    const raw = localStorage.getItem(USER_KEY)
    return raw ? (JSON.parse(raw) as AuthUser) : null
  } catch {
    return null
  }
}

/** 是否已登录（本地有 token）。 */
export function isAuthenticated(): boolean {
  const token = getToken()
  return token !== null && token.length > 0
}

/**
 * 清除登录态。
 *
 * <p><b>只清本地的</b> —— 服务端令牌失效要走 {@code POST /api/auth/logout}
 * （它会把 epoch 加一，让<b>所有设备</b>的旧令牌失效）。</p>
 */
export function clearAuth(): void {
  try {
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
  } catch {
    // 忽略
  }
}

/**
 * 构造带鉴权头的请求头。
 *
 * <p>⚠️ <b>不要在这里判断 401</b> —— 响应处理统一在 {@code api/http.ts}，
 * 那里能拿到 URL、能决定是否跳登录页。</p>
 */
export function authHeaders(extra?: Record<string, string>): Record<string, string> {
  const headers: Record<string, string> = { ...extra }
  const token = getToken()
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }
  return headers
}
