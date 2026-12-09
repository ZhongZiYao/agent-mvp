import type { KnowledgeStreamEvent } from '@/types/api'
import { authHeaders, clearAuth } from './auth'
import { EVENT_UNAUTHORIZED, ForbiddenError, UnauthorizedError } from './http'
import { parseChunk, toKnowledgeEvent } from './sse'

/**
 * 知识状态流（SSE）接入 —— <b>fetch + ReadableStream</b>。
 *
 * <h3>★ 为什么不能用 EventSource</h3>
 * <p>{@code EventSource} <b>不能自定义请求头</b> ⇒ 带不了 {@code Authorization}
 * ⇒ 这个端点会被后端的鉴权拦截器挡下（{@code @RequireAdmin}）。
 * 与 mvp-web 的聊天流是同一个约束、同一套解法。</p>
 *
 * <h3>★ 断线重连（指数退避）</h3>
 * <p>SSE 是长连接：后端重启、代理超时、网络抖动都会把它掐断。
 * <b>不重连 ⇒ 页面上的状态永远停在旧值</b>（管理员会以为卡住了）。
 * 所以这里做了「读一遍 → 断了就退避等待 → 再连」循环：</p>
 * <ul>
 *   <li>退避时长 {@code base × 2^(n-1)}，封顶 {@code maxDelayMs}
 *       ⇒ <b>不会因为后端长时间不可用而把浏览器打成请求风暴</b>；</li>
 *   <li>最多重连 {@code maxRetries} 次 ⇒ 失败后停下来，把状态摆出来
 *       （界面显示「已断开」比无限重试更诚实）；</li>
 *   <li>401 / 403 <b>不重连</b>：重登也解决不了「不是管理员」，
 *       重连只会刷 401 日志。</li>
 * </ul>
 */

/** 流连接状态（界面据此显示「后端状态提示」）。 */
export type StreamStatus = 'idle' | 'connecting' | 'open' | 'reconnecting' | 'closed' | 'failed'

/** 连接参数。 */
export interface ConnectOptions {
  /** 收到一帧就调一次。 */
  onEvent: (event: KnowledgeStreamEvent) => void
  /** 连接状态变化。 */
  onStatus?: (status: StreamStatus, detail?: string) => void
  /** 取消信号（页面卸载 / 登出时中断）。 */
  signal?: AbortSignal
  /** 最多重连几次。 */
  maxRetries?: number
  /** 首次退避时长（毫秒）。 */
  baseDelayMs?: number
  /** 退避上限（毫秒）。 */
  maxDelayMs?: number
}

/**
 * 计算第 {@code attempt} 次重连的等待时长。
 *
 * <p>纯函数 ⇒ 可以直接单测（退避算错了的现场表现是「后端一挂前端疯狂重连」，
 * 在浏览器里很难复现）。</p>
 *
 * @param attempt     第几次重连（从 1 开始）
 * @param baseDelayMs 首次退避时长
 * @param maxDelayMs  退避上限
 */
export function backoffDelay(
  attempt: number,
  baseDelayMs: number,
  maxDelayMs: number,
): number {
  const safeAttempt = Math.max(1, Math.floor(attempt))
  const raw = baseDelayMs * 2 ** (safeAttempt - 1)
  return Math.min(raw, maxDelayMs)
}

/**
 * 连接知识状态流，<b>断线自动重连</b>。
 *
 * <p>整个生命周期由调用方控制：传 {@code signal} 即可随时中断。</p>
 */
export async function connectKnowledgeStream(options: ConnectOptions): Promise<void> {
  const {
    onEvent,
    onStatus,
    signal,
    maxRetries = 6,
    baseDelayMs = 1000,
    maxDelayMs = 30_000,
  } = options

  let attempt = 0

  for (;;) {
    if (signal?.aborted) {
      onStatus?.('closed')
      return
    }

    onStatus?.(attempt === 0 ? 'connecting' : 'reconnecting')

    try {
      await readOnce(signal, onEvent, onStatus)
      // 流正常结束（服务端 complete）⇒ 也当作「断了」⇒ 走重连
    } catch (e) {
      if (signal?.aborted) {
        onStatus?.('closed')
        return
      }
      if (e instanceof UnauthorizedError || e instanceof ForbiddenError) {
        // ★ 不重连：这两种是「身份问题」，重试没有意义
        onStatus?.('failed', e.message)
        throw e
      }
    }

    attempt += 1
    if (attempt > maxRetries) {
      onStatus?.('failed', `已重连 ${maxRetries} 次仍未成功`)
      return
    }

    const delay = backoffDelay(attempt, baseDelayMs, maxDelayMs)
    onStatus?.('reconnecting', `${Math.round(delay / 1000)} 秒后重连（第 ${attempt} 次）`)

    const aborted = await sleep(delay, signal)
    if (aborted) {
      onStatus?.('closed')
      return
    }
  }
}

/**
 * 读一遍流（连上 → 读到结束）。
 *
 * <p>⚠️ 必须保留「上一段没解析完的残余」——
 * 一个 chunk 可能切在帧中间，丢残余就会丢帧。</p>
 */
async function readOnce(
  signal: AbortSignal | undefined,
  onEvent: (event: KnowledgeStreamEvent) => void,
  onStatus?: (status: StreamStatus, detail?: string) => void,
): Promise<void> {
  const response = await fetch('/api/knowledge/stream', {
    method: 'GET',
    headers: authHeaders({ Accept: 'text/event-stream' }),
    signal,
  })

  // ── 401：与 http.ts 同一套处理（清 token + 通知上层跳登录页）──────
  if (response.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent(EVENT_UNAUTHORIZED))
    throw new UnauthorizedError('登录已过期，请重新登录')
  }

  // ── 403：已登录但不是管理员 —— 重连也没用，直接失败 ───────────────
  if (response.status === 403) {
    throw new ForbiddenError(10005, '需要管理员权限才能订阅知识状态')
  }

  if (!response.ok) {
    throw new Error(`HTTP ${response.status} ${response.statusText}`)
  }

  // 响应头到了 ⇒ 通道已建立
  onStatus?.('open')

  const body = response.body
  if (!body) {
    throw new Error('SSE 响应没有 body')
  }

  const reader = body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) {
        break
      }
      buffer += decoder.decode(value, { stream: true })

      // ⚠️ 用增量解析而不是「整段 parseFrames」：
      //    parseChunk 会把【没构成完整帧的残余】留在 rest 里，只把完整帧交出来。
      const { frames, rest } = parseChunk(buffer)
      buffer = rest

      for (const frame of frames) {
        const event = toKnowledgeEvent(frame)
        if (event) {
          onEvent(event)
        }
      }
    }
  } finally {
    reader.releaseLock()
  }
}

/**
 * 等待 {@code ms} 毫秒。
 *
 * @returns true = 被中断（signal 触发），false = 正常等完
 */
function sleep(ms: number, signal?: AbortSignal): Promise<boolean> {
  return new Promise((resolve) => {
    if (signal?.aborted) {
      resolve(true)
      return
    }
    const onAbort = (): void => {
      clearTimeout(timer)
      resolve(true)
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort)
      resolve(false)
    }, ms)
    signal?.addEventListener('abort', onAbort, { once: true })
  })
}
