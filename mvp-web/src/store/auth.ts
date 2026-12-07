import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as authApi from '@/api/session'
import { clearAuth, getAuthUser, getToken, type AuthUser } from '@/api/auth'

/**
 * 鉴权状态 —— <b>登录 / 登出 / 启动校验</b>。
 *
 * <h3>★ 三条状态</h3>
 * <ul>
 *   <li>{@code checking}：启动时正在校验本地 token 是否还有效 ——
 *       <b>这段时间不能直接跳登录页</b>，否则每次刷新都要重新登录；</li>
 *   <li>{@code authenticated}：已登录；</li>
 *   <li>未登录：{@code user == null}。</li>
 * </ul>
 *
 * <p><b>⚠️ 为什么要有 {@code checking}</b>：本地有 token 不代表服务端认它
 * （可能已过期，或被「踢人」失效）。启动时必须调一次 {@code /api/auth/me} 才知道真相。
 * <b>而这个校验是异步的</b> —— 在它返回之前，界面不该抢跑。</p>
 */
export const useAuthStore = defineStore('auth', () => {
  const user = ref<AuthUser | null>(getAuthUser())
  const checking = ref(false)
  const error = ref('')

  const authenticated = computed(() => user.value !== null && getToken() !== null)

  /**
   * 启动时校验本地 token。
   *
   * <p>调用 {@code /api/auth/me}：401 会被统一 HTTP 层清 token 并抛
   * {@code UnauthorizedError}，这里接住即可。</p>
   */
  async function bootstrap(): Promise<void> {
    if (!getToken()) {
      user.value = null
      return
    }
    checking.value = true
    try {
      user.value = await authApi.me()
    } catch {
      // 令牌失效 —— 统一 HTTP 层已清本地，这里只同步状态
      user.value = null
    } finally {
      checking.value = false
    }
  }

  /** 登录。 */
  async function login(username: string, password: string): Promise<void> {
    error.value = ''
    try {
      user.value = await authApi.login(username, password)
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      throw e
    }
  }

  /** 注册（注册后自动登录）。 */
  async function register(username: string, password: string, nickname?: string): Promise<void> {
    error.value = ''
    try {
      user.value = await authApi.register(username, password, nickname)
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e)
      throw e
    }
  }

  /**
   * 登出。
   *
   * <p>★ 先调服务端（让所有设备的旧令牌失效），再清本地。
   * 顺序反了的话，服务端调用会因本地 token 已清而 401，
   * 导致「登出没生效」—— 这正是本站 SSE 租约那类「顺序敏感」的同一类问题。</p>
   */
  async function logout(): Promise<void> {
    await authApi.logout()
    clearAuth()
    user.value = null
  }

  /** 被 401 打断时由 App 调用：只同步本地状态（HTTP 层已清 token）。 */
  function markUnauthorized(): void {
    user.value = null
  }

  return {
    user,
    checking,
    error,
    authenticated,
    bootstrap,
    login,
    register,
    logout,
    markUnauthorized,
  }
})
