/**
 * ★ 站 98：<b>哪些页面需要管理员</b>（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <h3>★ 为什么必须收在一处</h3>
 * <p>改造前这个判定写在布局组件里，而且<b>只管了 {@code /knowledge}</b>：</p>
 * <p>⇒ 非管理员直接敲 {@code /dashboard} 的 URL ⇒ 前端<b>照常发请求</b>
 * ⇒ 后端回 403 ⇒ 页面顶部一条红色报错 ⇒ 看起来就是「看板的请求有问题」。</p>
 * <p>★ 正确做法：<b>前端先判角色再发请求</b>（少一次无谓请求、也不会有红色报错条），
 * 后端的 {@code @RequireAdmin} 仍然是<b>真正的门</b>（前端只挡「别给普通用户看入口」）。</p>
 *
 * <p>⚠️ <b>前缀匹配必须精确到路径段</b>：
 * 用 {@code startsWith('/knowledge')} 会把 {@code /knowledge-foo} 也算进去
 * ⇒ 这里统一用「相等 或 以 / + 分隔符开头」。</p>
 */

/**
 * 需要 ADMIN 角色的页面路径。
 *
 * <p>★ 站 110（批次 A）：跟着新 IA 全量更新 ——
 * 管理台<b>整站都是管理员专属</b>（普通用户的界面在另一个前端工程 mvp-web 里）。
 * ⇒ 新增页面时必须同时加进这份名单，否则普通用户会看到能点、点了报 403 的入口。</p>
 */
export const ADMIN_ONLY_PATHS = [
  '/dashboard',
  '/agents',
  '/skills',
  '/knowledge',
  '/graph',
  '/intent-tree',
  '/intents',
  '/pipelines',
  '/pipeline-tasks',
  '/query-mappings',
  '/traces',
  '/changes',
  '/users',
  '/sample-questions',
  '/system',
] as const

/**
 * 这个路径是不是管理员专属页面。
 *
 * @param path 路由路径（如 {@code /dashboard}）
 */
export function isAdminOnlyPath(path: string | null | undefined): boolean {
  if (!path) {
    return false
  }
  const value = path.split('?')[0].split('#')[0]
  return ADMIN_ONLY_PATHS.some(
    (prefix) => value === prefix || value.startsWith(`${prefix}/`),
  )
}

/**
 * 这个角色是不是管理员（★ 空值一律当普通用户 —— 宁可少给权限）。
 *
 * <p>★ 为什么单独抽出来：<b>「能不能进管理台」这一个判断要用在三个地方</b>
 * （登录时拦截 / 启动校验 / 菜单显隐）⇒ 散着写就会有一处漏判。</p>
 */
export function isAdminRole(role: string | null | undefined): boolean {
  return (role || '').trim().toUpperCase() === 'ADMIN'
}

/** 角色的展示名（给人看）。 */
export function roleLabel(role: string | null | undefined): string {
  return isAdminRole(role) ? '管理员' : '普通用户'
}
