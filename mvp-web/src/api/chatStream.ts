import type { ChatRequest, ChatStreamEvent } from '@/types/api'
import { parseChunk, toStreamEvent } from './sse'
import { describeFailure } from './http'
import { authHeaders, clearAuth } from './auth'
import { EVENT_UNAUTHORIZED, UnauthorizedError } from './http'

/**
 * 流式聊天接入 —— SSE。
 *
 * <p><b>为什么用 fetch + ReadableStream 而不是 EventSource</b>：
 * {@code EventSource} 只支持 GET，而本项目的流式端点是
 * {@code POST /api/chat/stream}（请求体带 message）。
 * 所以只能自己读流、自己解帧（见 {@link ./sse}）。</p>
 *
 * <p><b>★ 站 9：带鉴权头</b> —— {@code EventSource} 还有一个硬伤：
 * <b>它不能自定义请求头</b>，所以带不了 {@code Authorization}。
 * 这也是必须用 fetch 的另一个理由。</p>
 *
 * <p><b>本函数的契约</b>：把后端的帧流翻译成强类型事件的异步迭代器。
 * <b>它不做任何状态管理</b> —— 那是 store 的事。</p>
 */

/**
 * 发起一次流式对话。
 *
 * @param request 会话号与用户消息
 * @returns 异步迭代器，逐个吐出后端事件
 */
export async function* chatStream(
  request: ChatRequest,
  signal?: AbortSignal,
): AsyncGenerator<ChatStreamEvent> {
  const response = await fetch('/api/chat/stream', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json; charset=utf-8' }),
    body: JSON.stringify(request),
    signal,
  })

  // ── 401：鉴权失败（与 http.ts 同一套处理：清 token + 通知上层）────
  if (response.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent(EVENT_UNAUTHORIZED))
    throw new UnauthorizedError('登录已过期，请重新登录')
  }

  if (!response.ok) {
    throw new Error(`流式聊天失败：${await describeFailure(response)}`)
  }

  const body = response.body
  if (!body) {
    throw new Error('流式聊天失败：响应没有 body')
  }
  yield* readEvents(body)
}

/**
 * ★ 站 42：<b>续订</b> —— 接回「刷新前正在进行的同一轮」。
 *
 * <p>业界的标准做法：客户端带着<b>最后收到的事件 id</b>（SSE 规范里的
 * {@code Last-Event-ID}）重连，服务端把 id 之后的帧<b>重放</b>一遍、
 * 再接上实时推送 ⇒ 页面看起来就是「接着流」。</p>
 *
 * <p>本项目用 fetch（{@code EventSource} 不能带 Authorization 头）⇒
 * 规范里的请求头带不了 ⇒ 改用 query 参数传同一个值（服务端等价的实现）。</p>
 *
 * @param turnId      那一轮的 turn 号（首帧里拿到）
 * @param lastEventId 已收到的最大事件 id（0 = 从头重放）
 */
export async function* resumeChatStream(
  turnId: string,
  lastEventId: number,
  signal?: AbortSignal,
): AsyncGenerator<ChatStreamEvent> {
  const url = `/api/chat/stream/${encodeURIComponent(turnId)}?lastEventId=${lastEventId}`
  const response = await fetch(url, {
    method: 'GET',
    headers: authHeaders({ Accept: 'text/event-stream' }),
    signal,
  })

  if (response.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent(EVENT_UNAUTHORIZED))
    throw new UnauthorizedError('登录已过期，请重新登录')
  }
  if (!response.ok) {
    throw new Error(`续订失败：${await describeFailure(response)}`)
  }
  const body = response.body
  if (!body) {
    throw new Error('续订失败：响应没有 body')
  }
  yield* readEvents(body)
}

/**
 * ★ 站 43：问后端「我当前那一轮还在跑吗」（刷新后用来找回正在进行的会话）。
 *
 * <p>【为什么需要】会话号与 turn 记账都要等【第一帧】才有 ⇒ 模型慢时
 * （本地 qwen3:8b 首 token 5~10 秒），用户在第一帧到达前刷新页面
 * ⇒ 前端没有任何凭据 ⇒ 只能回空页面。而 turn 是请求进来就建好的
 * ⇒ 这里能立刻问到。</p>
 *
 * @returns 有在跑的那一轮就返回 {@code {turnId, sessionId}}；没有 ⇒ null
 */
export async function fetchActiveTurn(): Promise<{ turnId: string; sessionId: string } | null> {
  const response = await fetch('/api/chat/turns/active', {
    method: 'GET',
    headers: authHeaders({ Accept: 'application/json' }),
  })
  if (response.status === 401) {
    clearAuth()
    window.dispatchEvent(new CustomEvent(EVENT_UNAUTHORIZED))
    throw new UnauthorizedError('登录已过期，请重新登录')
  }
  if (!response.ok) {
    return null
  }
  const payload = (await response.json()) as { turnId?: string; sessionId?: string }
  if (!payload || typeof payload.turnId !== 'string' || typeof payload.sessionId !== 'string') {
    return null
  }
  return { turnId: payload.turnId, sessionId: payload.sessionId }
}

/**
 * 读一段 SSE 流并逐帧吐出强类型事件（首轮与续订共用）。
 *
 * <p>⚠️ 必须保留「上一段没解析完的残余」—— 一个 chunk 可能切在帧中间，
 * 丢残余就会丢帧。</p>
 */
async function* readEvents(body: ReadableStream<Uint8Array>): AsyncGenerator<ChatStreamEvent> {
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
      //    parseChunk 会把【没构成完整帧的残余】留在 rest 里，
      //    只把完整帧交出来。CRLF 换行下也不会切错位置。
      const { frames, rest } = parseChunk(buffer)
      buffer = rest

      for (const frame of frames) {
        const event = toStreamEvent(frame)
        if (event) {
          yield event
        }
      }
    }
  } finally {
    reader.releaseLock()
  }
}
