import { createPinia } from 'pinia'

/**
 * 全局 Pinia 实例 —— <b>单独一个文件</b>是为了让路由守卫也能用它。
 *
 * <p>路由守卫在 {@code router/index.ts} 里跑，那时尚未 {@code app.use(pinia)}，
 * 若守卫里直接调 {@code useAuthStore()} 会拿到「没有活动 pinia」的报错。
 * 显式传实例（{@code useAuthStore(pinia)}）是最稳的做法。</p>
 */
export const pinia = createPinia()
