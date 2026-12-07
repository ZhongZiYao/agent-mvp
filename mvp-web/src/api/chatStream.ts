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

  const reader = body.getReader()
  const decoder = new TextDecoder('utf-8')
  // ⚠️ 必须保留「上一段没解析完的残余」——
  //    一个 chunk 可能切在帧中间，丢残余就会丢帧。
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
