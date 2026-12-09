import 'vue-router'

/**
 * 路由元信息的类型扩展。
 *
 * <p>没有这段，{@code route.meta.title} 会是 {@code unknown}，
 * 标签页标题那一步就得到处写 as 断言。</p>
 */
declare module 'vue-router' {
  interface RouteMeta {
    /** 页面标题（面包屑 / 标签页用）。 */
    title?: string
    /** 不需要登录即可访问。 */
    public?: boolean
  }
}

export {}
