import { describe, expect, it } from 'vitest'
import { parseFrames, toStreamEvent } from './sse'

/**
 * SSE 解析的契约测试。
 *
 * <p><b>为什么解析器要单独测</b>：SSE 是「文本协议」，
 * 帧边界（空行）、字段前缀、注释行、CRLF —— 这些细节一旦理解错了，
 * 现象是「偶发丢帧」或「整段乱码」，很难在浏览器里复现。
 * <b>把解析写成纯函数，就能用字符串直接测边界。</b></p>
 */
describe('SSE 帧解析', () => {
  it('一帧：event + data，以空行结束', () => {
    const frames = parseFrames('event: delta\ndata: {"text":"你好"}\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('delta')
    expect(frames[0].data).toBe('{"text":"你好"}')
  })

  it('连续三帧各自成段', () => {
    const raw =
      'event: delta\ndata: {"text":"您"}\n\n' +
      'event: delta\ndata: {"text":"好"}\n\n' +
      'event: done\ndata: {"sessionId":"s-1","reply":"您好"}\n\n'

    const frames = parseFrames(raw)

    expect(frames).toHaveLength(3)
    expect(frames.map((f) => f.event)).toEqual(['delta', 'delta', 'done'])
  })

  it('冒号后的空格要去掉（SSE 规范要求）', () => {
    const frames = parseFrames('event: delta\ndata: {"text":"x"}\n\n')

    expect(frames[0].data).toBe('{"text":"x"}')
  })

  it('CRLF 换行同样能解析', () => {
    const frames = parseFrames('event: delta\r\ndata: {"text":"x"}\r\n\r\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('delta')
    expect(frames[0].data).toBe('{"text":"x"}')
  })

  it('注释行（心跳）被忽略', () => {
    const frames = parseFrames(': keep-alive\n\nevent: delta\ndata: {"text":"x"}\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('delta')
  })

  it('末尾没有空行的半帧不产出（等下一段拼上）', () => {
    // 这正是流式分块时的常态：一个 chunk 可能切在帧中间
    const frames = parseFrames('event: delta\ndata: {"text":"部分')

    expect(frames).toHaveLength(0)
  })

  it('多行 data 用 \\n 连接（SSE 规范）', () => {
    const frames = parseFrames('event: delta\ndata: 第一行\ndata: 第二行\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].data).toBe('第一行\n第二行')
  })

  it('未知事件名解析成 null（向前兼容，不让前端崩）', () => {
    const event = toStreamEvent({ event: 'heartbeat', data: '{}' })

    expect(event).toBeNull()
  })

  it('delta 帧解析出 text', () => {
    const event = toStreamEvent({ event: 'delta', data: '{"text":"您好"}' })

    expect(event).toEqual({ type: 'delta', text: '您好' })
  })

  it('done 帧解析出 sessionId 与 reply', () => {
    const event = toStreamEvent({ event: 'done', data: '{"sessionId":"s-1","reply":"完整答复"}' })

    expect(event).toEqual({ type: 'done', sessionId: 's-1', reply: '完整答复' })
  })

  it('error 帧解析出 message', () => {
    const event = toStreamEvent({ event: 'error', data: '{"message":"流式请求失败"}' })

    expect(event).toEqual({ type: 'error', message: '流式请求失败' })
  })

  it('data 是坏 JSON 时返回 null 而不是抛异常', () => {
    const event = toStreamEvent({ event: 'delta', data: 'not-json' })

    expect(event).toBeNull()
  })

  it('error 帧的 data 是坏 JSON 时给出兜底消息', () => {
    const event = toStreamEvent({ event: 'error', data: 'not-json' })

    expect(event).toEqual({ type: 'error', message: '流式请求失败' })
  })
})
