import type { Result } from '@/types/api'
import { authHeaders, clearAuth } from './auth'

/**
 * HTTP 统一出入口 —— <b>所有请求都走这里</b>。
 *
 * <h3>★ 为什么必须统一</h3>
 * <p>mvp-web 的教训是「能力只接在一条路上」：
 * 鉴权如果只有部分请求带 token、只有部分请求处理 401，
 * 就会出现「A 页面正常、B 页面莫名 401」的诡异现象。</p>
 *
 * <h3>★ 401 的处理</h3>
 * <ol>
 *   <li>清本地 token；</li>
 *   <li>派发自定义事件 {@code mvp-admin:unauthorized}，由 App 监听并跳登录页；</li>
 *   <li>抛出明确的错误（让调用方能显示「登录已过期」而不是「网络错误」）。</li>
 * </ol>
 *
 * <h3>★ 403 的处理（与 401 分开）</h3>
 * <p>后端 {@code AuthInterceptor} 对「已登录但不是管理员」返回 <b>HTTP 403</b>
 * （body 里 code=10005）。<b>403 不能跳登录页</b> ——
 * 重新登录也不会让普通用户变成管理员，跳登录页只会让用户反复登录却还是进不去。
 * 所以这里抛 {@link ForbiddenError}，由界面显示 403 页。</p>
 *
 * <p><b>⚠️ 不用 axios 的理由</b>：本项目只有几个请求，
 * 一个带拦截的 fetch 包装就够了 —— 少一个依赖、多一份可控。</p>
 */

/** 401 时派发的事件名（App.vue 监听它跳登录页）。 */
export const EVENT_UNAUTHORIZED = 'mvp-admin:unauthorized'

/** 业务错误（后端返回 code != 0）。 */
export class ApiError extends Error {
  /** 业务错误码。 */
  readonly code: number

  constructor(code: number, message: string) {
    super(message)
    this.name = 'ApiError'
    this.code = code
  }
}

/** 未登录 / 令牌失效。 */
export class UnauthorizedError extends Error {
  constructor(message = '登录已过期，请重新登录') {
    super(message)
    this.name = 'UnauthorizedError'
  }
}

/** 已登录但权限不足（需要管理员）。 */
export class ForbiddenError extends Error {
  /** 业务错误码（后端用 10005）。 */
  readonly code: number

  constructor(code: number, message = '需要管理员权限才能管理知识库') {
    super(message)
    this.name = 'ForbiddenError'
    this.code = code
  }
}

/**
 * 发起请求并解析统一响应体。
 *
 * @param path    路径（相对，如 {@code /api/knowledge/documents}）
 * @param options fetch 选项
 * @returns 响应体里的 {@code data}
 * @throws ApiError           业务失败（code != 0）
 * @throws UnauthorizedError  401
 * @throws ForbiddenError     403
 */
export async function request<T>(
  path: string,
  options: RequestInit = {},
): Promise<T> {
  const headers = authHeaders({
    ...(options.headers as Record<string, string> | undefined),
  })

  // ⚠️ FormData 不能手动设 Content-Type ——
  //    浏览器要自己补 multipart boundary，手动设了会解析失败。
  const isFormData =
    typeof FormData !== 'undefined' && options.body instanceof FormData
  if (!isFormData) {
    headers['Content-Type'] = 'application/json; charset=utf-8'
  }

  const response = await fetch(path, { ...options, headers })

  // ── 401：鉴权失败（HTTP 层，不是业务码）──────────────────────────
  if (response.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent(EVENT_UNAUTHORIZED))
    let message = '登录已过期，请重新登录'
    try {
      const body = (await response.json()) as Result<unknown>
      if (body?.message) {
        message = body.message
      }
    } catch {
      // 响应体不是 JSON —— 用默认文案
    }
    throw new UnauthorizedError(message)
  }

  // ── 403：已登录但不是管理员（★ 不是「未登录」，别跳登录页）──────
  if (response.status === 403) {
    let message = '需要管理员权限才能管理知识库'
    let code = 10005
    try {
      const body = (await response.json()) as Result<unknown>
      if (body?.message) {
        message = body.message
      }
      if (typeof body?.code === 'number') {
        code = body.code
      }
    } catch {
      // 响应体不是 JSON —— 用默认文案
    }
    throw new ForbiddenError(code, message)
  }

  // ── 其它 HTTP 错误 ───────────────────────────────────────────────
  if (!response.ok) {
    throw new Error(`HTTP ${response.status} ${response.statusText}`)
  }

  // ── 业务错误码 ───────────────────────────────────────────────────
  const body = (await response.json()) as Result<T>
  if (body.code !== 0) {
    throw new ApiError(body.code, body.message || '请求失败')
  }
  return body.data as T
}

/** POST JSON。 */
export function post<T>(path: string, payload: unknown): Promise<T> {
  return request<T>(path, { method: 'POST', body: JSON.stringify(payload) })
}

/** POST multipart/form-data（上传文件）。 */
export function postForm<T>(path: string, form: FormData): Promise<T> {
  return request<T>(path, { method: 'POST', body: form })
}

/** GET。 */
export function get<T>(path: string): Promise<T> {
  return request<T>(path, { method: 'GET' })
}

/** PATCH。 */
export function patch<T>(path: string, payload: unknown): Promise<T> {
  return request<T>(path, { method: 'PATCH', body: JSON.stringify(payload) })
}

/** PUT。 */
export function put<T>(path: string, payload: unknown): Promise<T> {
  return request<T>(path, { method: 'PUT', body: JSON.stringify(payload) })
}

/** DELETE。 */
export function del<T>(path: string): Promise<T> {
  return request<T>(path, { method: 'DELETE' })
}

/** 统一的失败信息：把状态码与响应体一起带上，便于排错。 */
export async function describeFailure(response: Response): Promise<string> {
  let body = ''
  try {
    body = await response.text()
  } catch {
    body = '<响应体读取失败>'
  }
  return `HTTP ${response.status} ${response.statusText}${body ? ` — ${body}` : ''}`
}
