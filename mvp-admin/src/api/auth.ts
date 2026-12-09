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
 * <p>本项目是 demo，且不涉及支付等高敏操作 —— 用 localStorage 可以接受。</p>
 *
 * <h3>★ 与 mvp-web 的 key 前缀不同</h3>
 * <p>两个前端跑在<b>不同的端口</b>（5181 / 5176），localStorage 按 origin 隔离，
 * 理论上不会互相污染。但 key 仍然加了 {@code mvp-admin.} 前缀 ——
 * 万一将来同域部署（反向代理到同一域名下的两个路径），
 * <b>共用 key 会让两个应用的登录态互相覆盖</b>。加前缀是零成本的隔离。</p>
 */

const TOKEN_KEY = 'mvp-admin.auth.token'
const USER_KEY = 'mvp-admin.auth.user'

/** 当前登录用户（前端展示用）。 */
export interface AuthUser {
  userId: string
  username: string
  nickname?: string
  /** 角色：USER / ADMIN。★ 知识库的写侧只给 ADMIN。 */
  role: string
}

/** 管理员角色值（后端 {@code com.example.mvp.security.UserRole.ADMIN}）。 */
export const ROLE_ADMIN = 'ADMIN'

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

/**
 * 只更新用户信息（不动 token）。
 *
 * <p><b>为什么需要它</b>：{@code GET /api/auth/me} 会带回最新的 role
 * —— 后端是「每次从库里读角色」（提权后刷新页面就能看到管理入口）。
 * 所以启动校验后要把 role 写回本地，否则刷新一下管理入口就消失了。</p>
 */
export function updateAuthUser(user: AuthUser): void {
  try {
    localStorage.setItem(USER_KEY, JSON.stringify(user))
  } catch {
    // 忽略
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
