import { createRouter, createWebHistory } from 'vue-router'
import { pinia } from '@/store'
import { useAuthStore } from '@/store/auth'
import routes from './routes'

/**
 * 路由实例 —— ★ 站 110（批次 A）后，路由表在 {@code ./routes.ts}（纯数据）。
 *
 * <p>★ 分开的理由：路由表是「导航配置」与「守卫测试」共同的事实，
 * 做成纯数据文件后测试不需要加载页面组件（也不会把 Element Plus 的样式拖进 Node 环境）。</p>
 */
const router = createRouter({
  history: createWebHistory(),
  routes,
})

/**
 * 登录守卫。
 *
 * <h3>★ 为什么先 {@code await auth.bootstrap()}</h3>
 * <p>本地有 token 不代表服务端认它（可能已过期）。
 * <b>但这也不能变成「每次刷新都跳登录页」</b> ——
 * 所以启动时异步校验一次，校验期间（{@code checking}）界面显示加载态。</p>
 *
 * <h3>★ 403 不在这里处理</h3>
 * <p>「不是管理员」<b>不是未登录</b>：跳登录页只会让用户反复登录却还是进不去。
 * 所以守卫只管「登录没登录」，角色判定交给界面（403 页）。</p>
 */
router.beforeEach(async (to) => {
  const auth = useAuthStore(pinia)
  await auth.bootstrap()

  if (to.meta.public) {
    // 已登录就别停在登录页（★ 首页现在是管理看板）
    return auth.authenticated ? { path: '/dashboard' } : true
  }

  if (!auth.authenticated) {
    return {
      path: '/login',
      query: to.fullPath === '/' ? {} : { redirect: to.fullPath },
    }
  }

  return true
})

export default router
