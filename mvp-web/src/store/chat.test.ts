import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { watch } from 'vue'
import type { ChatStreamEvent } from '@/types/api'

// vi.mock 会被提升到 import 之上，所以桩函数必须用 vi.hoisted 一起提升，
// 否则工厂里引用它会撞 TDZ。
const { chatStream } = vi.hoisted(() => ({ chatStream: vi.fn() }))
vi.mock('@/api/chatStream', () => ({ chatStream }))

import { useChatStore } from './chat'

/** 造一个逐帧吐出事件的假流。 */
function streamOf(...events: ChatStreamEvent[]): AsyncGenerator<ChatStreamEvent> {
  return (async function* () {
    for (const e of events) {
      yield e
    }
  })()
}

describe('chat store（流式一条路）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    chatStream.mockReset()
  })

  it('发送时先建两条气泡（用户 + 助手占位），再发请求', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: '已签收' }))
    const chat = useChatStore()

    const pending = chat.send('我的订单到哪了')
    // 请求还没产出第一帧，占位气泡就已经在了 —— 乐观更新
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[0].role).toBe('user')
    expect(chat.messages[0].status).toBe('done')
    expect(chat.messages[1].role).toBe('assistant')
    expect(chat.messages[1].status).toBe('pending')
    expect(chat.messages[1].content).toBe('')
    expect(chat.sending).toBe(true)

    await pending
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].status).toBe('done')
    expect(chat.messages[1].content).toBe('已签收')
    expect(chat.sending).toBe(false)
  })

  it('★ 打字机效果：delta 逐片追加到同一条气泡', async () => {
    chatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '您的' },
        { type: 'delta', text: '订单' },
        { type: 'delta', text: '已发货' },
        { type: 'done', sessionId: 's-1', reply: '您的订单已发货' },
      ),
    )
    const chat = useChatStore()

    await chat.send('查询')

    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].content).toBe('您的订单已发货')
    expect(chat.messages[1].status).toBe('done')
  })

  it('★ 流式过程中 sending 保持 true（streaming 状态也要算「在飞」）', async () => {
    // 造一个「吐一帧就停住」的流，用它检查中间态
    let release: (() => void) | undefined
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })

    chatStream.mockReturnValue(
      (async function* () {
        yield { type: 'delta', text: '正在打字' }
        await gate
        yield { type: 'done', sessionId: 's-1', reply: '正在打字' }
      })(),
    )
    const chat = useChatStore()

    const pending = chat.send('查询')
    // 等一帧到达
    await Promise.resolve()
    await Promise.resolve()
    await Promise.resolve()

    // ⚠️ 这就是那个坑：中间态是 'streaming'，若 sending 只认 'pending'，
    // 这里会是 false —— 输入框提前解锁，用户能并发发第二条。
    expect(chat.messages[1].status).toBe('streaming')
    expect(chat.sending).toBe(true)

    release?.()
    await pending
    expect(chat.sending).toBe(false)
  })

  it('★ 失败时保留已收到的内容，不闪回空白', async () => {
    chatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '您的订单' },
        { type: 'error', message: '上游超时' },
      ),
    )
    const chat = useChatStore()

    await chat.send('查询')

    expect(chat.messages[1].status).toBe('error')
    expect(chat.messages[1].content).toContain('您的订单')
    expect(chat.messages[1].content).toContain('上游超时')
    expect(chat.hint).not.toBe('')
    expect(chat.sending).toBe(false)
  })

  it('流抛异常时也保留半截内容并标 error', async () => {
    chatStream.mockImplementation(() => {
      throw new Error('连接被重置')
    })
    const chat = useChatStore()

    await expect(chat.send('会失败的一句')).resolves.toBeUndefined()

    expect(chat.messages[1].status).toBe('error')
    expect(chat.messages[1].content).toContain('连接被重置')
    expect(chat.hint).not.toBe('')
  })

  it('会话号沿用后端返回的那一个（首次请求由后端生成）', async () => {
    chatStream.mockReturnValue(
      streamOf({ type: 'done', sessionId: 'backend-generated', reply: 'ok' }),
    )
    const chat = useChatStore()
    const before = chat.sessionId

    await chat.send('第一句')

    expect(chat.sessionId).toBe('backend-generated')
    expect(chat.sessionId).not.toBe(before)
  })

  it('后续请求带上同一个 sessionId，多轮对话命中同一份短期记忆', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: 'ok' }))
    const chat = useChatStore()

    await chat.send('第一句')
    await chat.send('第二句')

    expect(chatStream).toHaveBeenNthCalledWith(1, {
      sessionId: expect.any(String),
      message: '第一句',
    })
    expect(chatStream).toHaveBeenNthCalledWith(2, { sessionId: 's-1', message: '第二句' })
  })

  it('空白消息不发请求', async () => {
    const chat = useChatStore()

    await chat.send('   \n\t ')

    expect(chatStream).not.toHaveBeenCalled()
    expect(chat.messages).toHaveLength(0)
  })

  it('clear 清空气泡并换一个新会话号', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: 'ok' }))
    const chat = useChatStore()
    await chat.send('一句')
    const before = chat.sessionId

    chat.clear()

    expect(chat.messages).toHaveLength(0)
    expect(chat.hint).toBe('')
    expect(chat.sessionId).not.toBe(before)
  })

  it('findById 返回的是响应式句柄 —— 改它会触发依赖更新', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: 'ok' }))
    const chat = useChatStore()
    await chat.send('一句')

    let hits = 0
    const stop = watch(
      () => chat.messages.map((m) => m.content),
      () => {
        hits += 1
      },
      { flush: 'sync' },
    )

    // send() 里落库之后就是靠这条路径回填的：必须从 messages.value 重新取，
    // 拿到的才是响应式代理；直接改 append() 返回的原始对象不会触发更新。
    const target = chat.findById(chat.messages[1].id)
    expect(target).toBeDefined()
    target!.content = '改代理'

    expect(hits).toBe(1)
    expect(chat.messages[1].content).toBe('改代理')

    // 对照组：脱离响应式图的普通对象，改它不触发
    const detached = { ...chat.messages[1] }
    detached.content = '改脱管对象'
    expect(hits).toBe(1)

    stop()
  })

  it('★ 流式增量拼接必须触发重渲染（打字机效果的前提）', async () => {
    chatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: 'A' },
        { type: 'delta', text: 'B' },
        { type: 'done', sessionId: 's-1', reply: 'AB' },
      ),
    )
    const chat = useChatStore()

    const pending = chat.send('查询')

    let hits = 0
    const stop = watch(
      () => chat.messages[1]?.content,
      () => {
        hits += 1
      },
      { flush: 'sync' },
    )

    await pending

    // 至少触发两次：'A' 与 'AB'
    expect(hits).toBeGreaterThanOrEqual(2)
    expect(chat.messages[1].content).toBe('AB')
    stop()
  })

  // ── ★ 站 9 竞态回归：流式进行中「新建会话」 ─────────────────────────────
  //
  // 【实测打红过】改造前：clear() 之后，旧流的 done 帧会把 sessionId 改回旧会话号
  // （临时探针实测 final=OLD-SESSION，而 clear() 给的是 web-aagn40s0）。
  // 后果：用户以为开了新会话，下一条消息其实接回旧会话的模型短期记忆与历史。
  //
  // 下面三条钉住同一个竞态的三个出口：会话号、提示条、新会话的请求参数。

  /** 造一个「吐一帧就停住、放开后才收尾」的流 —— 用来把 clear() 插进流中间。 */
  function gatedStream(
    tail: ChatStreamEvent,
  ): { stream: AsyncGenerator<ChatStreamEvent>; release: () => void } {
    let release!: () => void
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    const stream = (async function* () {
      yield { type: 'delta', text: '正在打字' } as ChatStreamEvent
      await gate
      yield tail
    })()
    return { stream, release }
  }

  it('★ 流式进行中 clear()：旧 done 帧不得把新会话号改回旧号', async () => {
    const { stream, release } = gatedStream({
      type: 'done',
      sessionId: 'OLD-SESSION',
      reply: '正在打字',
    })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))
    expect(chat.sending).toBe(true)

    chat.clear()
    const fresh = chat.sessionId
    expect(fresh).not.toBe('OLD-SESSION')

    release()
    await pending

    // ★ 核心断言：新会话号必须还是 clear() 给的那一个
    expect(chat.sessionId).toBe(fresh)
    // 旧流的正文也不许落到新会话里
    expect(chat.messages).toHaveLength(0)
    expect(chat.hint).toBe('')
  })

  it('★ 流式进行中 clear()：旧流的 error 帧不得污染新会话的提示条', async () => {
    const { stream, release } = gatedStream({ type: 'error', message: '上游超时' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))

    chat.clear()
    release()
    await pending

    // 错误属于旧会话，新会话的提示条必须是干净的
    expect(chat.hint).toBe('')
    expect(chat.messages).toHaveLength(0)
  })

  it('★ clear() 之后的新消息走新会话号，不会被旧流带回去', async () => {
    const { stream, release } = gatedStream({
      type: 'done',
      sessionId: 'OLD-SESSION',
      reply: '正在打字',
    })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('第一句')
    await new Promise((r) => setTimeout(r, 0))
    chat.clear()
    const fresh = chat.sessionId
    release()
    await pending

    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: fresh, reply: 'ok' }))
    await chat.send('第二句')

    // ★ 用户可见的后果：第二条必须发在新会话上，而不是被旧流的 done 帧拖回 OLD-SESSION
    expect(chatStream).toHaveBeenNthCalledWith(2, { sessionId: fresh, message: '第二句' })
  })

  it('正常收尾仍然沿用后端回的会话号（守卫不能误伤）', async () => {
    chatStream.mockReturnValue(
      streamOf({ type: 'done', sessionId: 'backend-generated', reply: 'ok' }),
    )
    const chat = useChatStore()

    await chat.send('第一句')

    expect(chat.sessionId).toBe('backend-generated')
  })
})
