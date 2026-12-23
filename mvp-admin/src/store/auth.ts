import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as accountApi from '@/api/account'
import { clearAuth, getAuthUser, getToken, updateAuthUser, type AuthUser } from '@/api/auth'
import { isAdminRole } from '@/views/users/access'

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
 * <p>⚠️ <b>为什么要有 {@code checking}</b>：本地有 token 不代表服务端认它
 * （可能已过期，或被「踢人」失效）。启动时必须调一次 {@code /api/auth/me} 才知道真相。
 * 而这个校验是<b>异步的</b> —— 在它返回之前，界面不该抢跑。</p>
 */
export const useAuthStore = defineStore('auth', () => {
  const user = ref<AuthUser | null>(getAuthUser())
  const checking = ref(false)
  /** 已经做过启动校验（避免每次路由跳转都打一次 /me）。 */
  const bootstrapped = ref(false)
  const error = ref('')

  const authenticated = computed(() => user.value !== null && getToken() !== null)

  /**
   * 是否管理员 —— <b>决定「知识库」入口显不显示</b>。
   *
   * <p>⚠️ 这只是「别给普通用户看入口」，<b>不是权限控制</b>：
   * 真正的门在后端（{@code @RequireAdmin}）。前端漏判最多是「看到了点不动」，
   * 后端漏判才是「普通用户改了知识库」。</p>
   */
  const isAdmin = computed(() => isAdminRole(user.value?.role))

  /**
   * 拉一次 {@code /api/auth/me}，刷新用户信息（<b>主要是 role</b>）。
   *
   * <p>★ <b>role 必须每次从服务端拉</b>：后端是「每次从库里读角色」
   * ⇒ 管理员刚给账号提权，刷新一下管理入口就出现了。</p>
   */
  async function refreshProfile(): Promise<void> {
    if (!getToken()) {
      user.value = null
      return
    }
    try {
      const me = await accountApi.me()
      const next: AuthUser = {
        userId: me.userId,
        username: me.username,
        nickname: user.value?.nickname,
        role: me.role || 'USER',
      }
      // ★ 站 98：管理台只对管理员开放 ⇒ 角色被回收（或本来就不是管理员）时，
      //   直接清掉本地登录态 ⇒ 路由守卫把他送回登录页，
      //   而不是让他停在一个「什么入口都没有」的空白页面上。
      if (!isAdminRole(next.role)) {
        clearAuth()
        user.value = null
        return
      }
      user.value = next
      // 把最新的 role 写回本地 —— 否则刷新一下管理入口就消失了
      updateAuthUser(next)
    } catch {
      // 令牌失效 —— 统一 HTTP 层已清本地，这里只同步状态
      user.value = null
    }
  }

  /**
   * 启动时校验本地 token。
   *
   * <p>调用 {@code /api/auth/me}：401 会被统一 HTTP 层清 token 并抛
   * {@code UnauthorizedError}，这里接住即可。</p>
   */
  async function bootstrap(): Promise<void> {
    if (bootstrapped.value) {
      return
    }
    if (!getToken()) {
      user.value = null
      bootstrapped.value = true
      return
    }
    checking.value = true
    try {
      await refreshProfile()
    } finally {
      checking.value = false
      bootstrapped.value = true
    }
  }

  /** 登录。 */
  async function login(username: string, password: string): Promise<void> {
    error.value = ''
    try {
      user.value = await accountApi.login(username, password)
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
   * 导致「登出没生效」。</p>
   */
  async function logout(): Promise<void> {
    await accountApi.logout()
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
    bootstrapped,
    error,
    authenticated,
    isAdmin,
    bootstrap,
    refreshProfile,
    login,
    logout,
    markUnauthorized,
  }
})
