import type { ChatStreamEvent, StreamDelta, StreamDone, StreamError } from '@/types/api'

/**
 * SSE 帧解析 —— <b>纯函数，可单测</b>。
 *
 * <p><b>为什么要自己解析</b>：浏览器的 {@code EventSource} 只支持 GET，
 * 而本项目的流式端点是 {@code POST /api/chat/stream}（请求体带 message）。
 * 所以走 {@code fetch} + {@code ReadableStream}，SSE 文本的解析就得自己写。</p>
 *
 * <p><b>帧格式（与后端 {@code ChatStreamController} 一一对应）</b>：
 * <pre>
 * event: delta
 * data: {"text":"..."}
 *
 * event: done
 * data: {"sessionId":"...","reply":"..."}
 * </pre>
 *
 * <h3>为什么必须是「增量解析」</h3>
 * <p>流式读取时，<b>一个 chunk 可能切在帧中间</b>。所以解析器不能只返回帧，
 * 还得告诉调用方<b>「哪一段还没解析完，留着等下一块」</b>。
 * 这就是 {@link parseChunk} 返回 {@code rest} 的原因。</p>
 *
 * <p>⚠️ <b>不能靠「找最后一个空行」来定位残余</b>：CRLF 换行时帧尾是 {@code \r\n\r\n}，
 * 用 {@code lastIndexOf('\n\n')} 会切错位置，导致丢帧或重复帧。
 * {@link parseChunk} 按<b>字符偏移</b>推进，不受换行符形态影响。</p>
 */

/**
 * 解析出的原始帧：事件名 + data 文本 + <b>事件 id</b>。
 *
 * <p>★ 站 42：{@code id} 是 SSE 规范里的<b>续订游标</b> ——
 * 服务端每帧带 {@code id:}，客户端记住最后一个，
 * 断线重连时带上它（{@code Last-Event-ID}）⇒ 服务端重放它之后的帧。
 * 没有 id 就没有续订（重连只能从头来）。</p>
 */
export interface RawFrame {
  event: string
  data: string
  /** 事件 id（后端用 turn 内递增的 seq）。 */
  id?: string
}

/** 增量解析的结果。 */
export interface ParseResult {
  /** 本次解析出的完整帧。 */
  frames: RawFrame[]
  /** 尚未构成完整帧的残余 —— 留着等下一块拼上。 */
  rest: string
}

/**
 * 增量解析一段 SSE 文本。
 *
 * @param buffer 累积缓冲区（历史残余 + 新到的块）
 * @returns 完整帧 + 残余
 */
export function parseChunk(buffer: string): ParseResult {
  const frames: RawFrame[] = []

  let event = ''
  let dataLines: string[] = []
  // ★ 站 42：事件 id（SSE 规范字段）—— 续订的游标
  let id: string | undefined

  // consumed：已构成完整帧的字符数（指向最后一个空行之后）
  let consumed = 0
  // lineStart：当前行的起始偏移
  let lineStart = 0

  // 按行推进，同时记录偏移量 —— \r?\n 两种换行都能处理
  const lineBreak = /\r?\n/g
  let match: RegExpExecArray | null

  while ((match = lineBreak.exec(buffer)) !== null) {
    const line = buffer.slice(lineStart, match.index)
    lineStart = match.index + match[0].length

    if (line === '') {
      // 空行 = 一帧结束
      if (event !== '' || dataLines.length > 0) {
        frames.push({ event, data: dataLines.join('\n'), id })
      }
      event = ''
      dataLines = []
      id = undefined
      consumed = lineStart
      continue
    }

    if (line.startsWith(':')) {
      // 注释行（心跳），忽略
      continue
    }

    const colon = line.indexOf(':')
    if (colon === -1) {
      // 没有冒号 —— 规范上属于「字段名 + 空格 + 值」，这里容错忽略
      continue
    }
    const field = line.slice(0, colon)
    // 规范：冒号后若有一个空格，去掉它
    let value = line.slice(colon + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      event = value
    } else if (field === 'data') {
      dataLines.push(value)
    } else if (field === 'id') {
      // ★ 站 42：SSE 规范的事件 id（续订游标）
      id = value
    }
  }

  return { frames, rest: buffer.slice(consumed) }
}

/**
 * 解析完整文本里的所有帧（一次性读完时用）。
 *
 * <p>⚠️ 末尾没有空行的那一帧<b>不会</b>被算作完整帧 ——
 * 这与 SSE 规范一致（没有终止空行就不算一条完整事件）。</p>
 */
export function parseFrames(chunk: string): RawFrame[] {
  return parseChunk(chunk).frames
}

/**
 * 把一帧解析成强类型事件。
 *
 * @returns 解析成功返回事件；data 不是合法 JSON 或事件名不认识时返回 null
 */
export function toStreamEvent(frame: RawFrame): ChatStreamEvent | null {
  switch (frame.event) {
    case 'delta': {
      const payload = safeParse(frame.data) as StreamDelta | null
      if (!payload || typeof payload.text !== 'string') {
        return null
      }
      // ★ 站 41：第一帧就可能带会话号 ⇒ 传上去（store 会立刻落盘 ⇒ 刷新后能回到同一轮）
      return {
        type: 'delta',
        text: payload.text,
        sessionId: typeof payload.sessionId === 'string' && payload.sessionId ? payload.sessionId : undefined,
        id: frame.id,
        turnId: typeof payload.turnId === 'string' && payload.turnId ? payload.turnId : undefined,
      }
    }
    case 'done': {
      const payload = safeParse(frame.data) as StreamDone | null
      if (!payload) {
        return null
      }
      return {
        type: 'done',
        sessionId: typeof payload.sessionId === 'string' ? payload.sessionId : '',
        reply: typeof payload.reply === 'string' ? payload.reply : '',
        id: frame.id,
      }
    }
    case 'error': {
      const payload = safeParse(frame.data) as StreamError | null
      return {
        type: 'error',
        message: payload && typeof payload.message === 'string' ? payload.message : '流式请求失败',
        id: frame.id,
      }
    }
    default:
      // 未知事件名 —— 忽略（向前兼容：后端加新帧类型不会让前端崩）
      return null
  }
}

/** JSON.parse 的安全版本。 */
function safeParse(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    return null
  }
}
