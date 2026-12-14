import { describe, expect, it } from 'vitest'
import { parseFrames, parseChunk, toKnowledgeEvent } from './sse'

/**
 * SSE 帧解析的契约测试。
 *
 * <p><b>为什么解析器要单独测</b>：SSE 是「文本协议」，
 * 帧边界（空行）、字段前缀、注释行、CRLF —— 这些细节一旦理解错了，
 * 现象是「偶发丢帧」或「整段乱码」，很难在浏览器里复现。
 * <b>把解析写成纯函数，就能用字符串直接测边界。</b></p>
 */
describe('SSE 帧解析', () => {
  it('一帧：event + data，以空行结束', () => {
    const frames = parseFrames('event: document\ndata: {"docId":"doc-1"}\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('document')
    expect(frames[0].data).toBe('{"docId":"doc-1"}')
  })

  it('握手帧与业务帧连续成段', () => {
    const raw =
      'event: ready\ndata: ok\n\n' +
      'event: document\ndata: {"docId":"doc-1","status":"PENDING"}\n\n'

    const frames = parseFrames(raw)

    expect(frames.map((f) => f.event)).toEqual(['ready', 'document'])
  })

  it('冒号后的空格要去掉（SSE 规范要求）', () => {
    const frames = parseFrames('event: document\ndata: {"docId":"x"}\n\n')

    expect(frames[0].data).toBe('{"docId":"x"}')
  })

  it('CRLF 换行同样能解析', () => {
    const frames = parseFrames('event: document\r\ndata: {"docId":"x"}\r\n\r\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('document')
  })

  it('注释行（心跳）被忽略', () => {
    const frames = parseFrames(': keep-alive\n\nevent: ready\ndata: ok\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].event).toBe('ready')
  })

  it('末尾没有空行的半帧不产出（等下一段拼上）', () => {
    // 这正是流式分块时的常态：一个 chunk 可能切在帧中间
    const frames = parseFrames('event: document\ndata: {"docId":"部分')

    expect(frames).toHaveLength(0)
  })

  it('多行 data 用 \\n 连接（SSE 规范）', () => {
    const frames = parseFrames('event: document\ndata: 第一行\ndata: 第二行\n\n')

    expect(frames).toHaveLength(1)
    expect(frames[0].data).toBe('第一行\n第二行')
  })

  it('增量解析：残余留在 rest 里，拼上下一段才是完整帧', () => {
    const first = parseChunk('event: document\ndata: {"docId":"doc-')
    expect(first.frames).toHaveLength(0)
    expect(first.rest).toBe('event: document\ndata: {"docId":"doc-')

    const second = parseChunk(`${first.rest}1"}\n\n`)
    expect(second.frames).toHaveLength(1)
    expect(second.frames[0].data).toBe('{"docId":"doc-1"}')
  })

  it('增量解析：一次收到多帧时全部产出', () => {
    const result = parseChunk(
      'event: ready\ndata: ok\n\nevent: document\ndata: {"docId":"a"}\n\n',
    )

    expect(result.frames.map((f) => f.event)).toEqual(['ready', 'document'])
    expect(result.rest).toBe('')
  })
})

describe('知识状态帧 → 事件', () => {
  it('ready 帧解析成握手事件', () => {
    expect(toKnowledgeEvent({ event: 'ready', data: 'ok' })).toEqual({ type: 'ready' })
  })

  // ★ 站 39：snapshot 帧（连接建立时的全量快照）
  it('snapshot 帧解析出文档数组', () => {
    const event = toKnowledgeEvent({
      event: 'snapshot',
      data: '[{"docId":"doc-1","docName":"a.md","status":"READY"}]',
    })

    expect(event?.type).toBe('snapshot')
    if (event?.type === 'snapshot') {
      expect(event.documents).toHaveLength(1)
      expect(event.documents[0].docId).toBe('doc-1')
    }
  })

  it('snapshot 帧数据不是数组 ⇒ 忽略（不崩）', () => {
    expect(toKnowledgeEvent({ event: 'snapshot', data: '{"docId":"x"}' })).toBeNull()
  })

  it('snapshot 帧里缺 docId 的项被过滤掉', () => {
    const event = toKnowledgeEvent({
      event: 'snapshot',
      data: '[{"docId":"doc-1"},{"nope":1}]',
    })

    if (event?.type === 'snapshot') {
      expect(event.documents).toHaveLength(1)
    }
  })

  it('document 帧解析出文档对象', () => {
    const event = toKnowledgeEvent({
      event: 'document',
      data: '{"docId":"doc-1","docName":"a.md","status":"READY","blockCount":3,"chunkCount":5}',
    })

    expect(event).toEqual({
      type: 'document',
      document: {
        docId: 'doc-1',
        docName: 'a.md',
        status: 'READY',
        blockCount: 3,
        chunkCount: 5,
      },
    })
  })

  it('未知事件名解析成 null（向前兼容，不让前端崩）', () => {
    expect(toKnowledgeEvent({ event: 'heartbeat', data: '{}' })).toBeNull()
  })

  it('data 是坏 JSON 时返回 null 而不是抛异常', () => {
    expect(toKnowledgeEvent({ event: 'document', data: 'not-json' })).toBeNull()
  })

  it('document 帧缺 docId 时返回 null（不往列表里塞垃圾）', () => {
    expect(toKnowledgeEvent({ event: 'document', data: '{"status":"READY"}' })).toBeNull()
  })
})
