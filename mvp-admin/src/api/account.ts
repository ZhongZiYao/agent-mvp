import { get, post } from './http'
import { setAuth, type AuthUser } from './auth'
import { isAdminRole } from '@/views/users/access'
import type { AuthReply, MeReply } from '@/types/api'

/**
 * 鉴权 API —— <b>所有请求都走 {@link ./http} 的统一出入口</b>。
 *
 * <p>这样 401 处理、token 注入只有一处逻辑。</p>
 */

/**
 * 登录。
 *
 * <h3>★ 站 98：非管理员【不进管理台】</h3>
 * <p>管理台的每一个页面都要 ADMIN 角色 ⇒ 非管理员登录后只能看到一片空白
 * ⇒ 与其「登录成功但什么都不能干」，不如<b>在登录这一层就挡住</b>，
 * 并明确告诉他「要管理员权限」。</p>
 *
 * <p>⚠️ <b>后端的登录接口不动</b>：客服端（另一个前端应用）用的是同一个接口，
 * 那边普通用户是<b>正常使用者</b> ⇒ 角色门槛只能加在这个应用里。</p>
 *
 * <p>⚠️ 拒绝时<b>不写本地登录态</b>：token 落到 localStorage
 * 就等于「人已经进来了，只是把门藏起来」。</p>
 */
export async function login(username: string, password: string): Promise<AuthUser> {
  const reply = await post<AuthReply>('/api/auth/login', { username, password })
  const user: AuthUser = {
    userId: reply.userId,
    username: reply.username,
    nickname: reply.nickname,
    // ⚠️ 兜底成 USER：老后端没返回 role 时，宁可少给权限
    role: reply.role || 'USER',
  }
  if (!isAdminRole(user.role)) {
    throw new Error('该账号没有管理台权限（需要管理员角色），请联系管理员开通')
  }
  setAuth(reply.token, user)
  return user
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

/**
 * ★ 站 98：当前登录用户是否还是管理员（★ 角色被回收时用）。
 *
 * <p>后端的角色是<b>每次从库里读</b> ⇒ 管理员降权后，
 * 下一次 {@code /api/auth/me} 就会看到新角色。</p>
 */
export function isAdminUser(user: AuthUser | null): boolean {
  return isAdminRole(user?.role)
}
