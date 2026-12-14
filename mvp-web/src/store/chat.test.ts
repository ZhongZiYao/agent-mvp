import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { watch } from 'vue'
import type { ChatStreamEvent } from '@/types/api'

// vi.mock 会被提升到 import 之上，所以桩函数必须用 vi.hoisted 一起提升，
// 否则工厂里引用它会撞 TDZ。
const { chatStream, listConversations, conversationHistory, deleteConversation } = vi.hoisted(() => ({
  chatStream: vi.fn(),
  listConversations: vi.fn(),
  conversationHistory: vi.fn(),
  deleteConversation: vi.fn(),
}))
vi.mock('@/api/chatStream', () => ({ chatStream }))
vi.mock('@/api/conversation', () => ({ listConversations, conversationHistory, deleteConversation }))

import { useChatStore, BUSY_HINT, PENDING_REPLY_HINT } from './chat'
import { useAuthStore } from './auth'

/** 造一个逐帧吐出事件的假流。 */
function streamOf(...events: ChatStreamEvent[]): AsyncGenerator<ChatStreamEvent> {
  return (async function* () {
    for (const e of events) {
      yield e
    }
  })()
}

/**
 * 造一个「吐一帧就停住、放开后才收尾」的流 —— 用来把「新建对话 / 切换会话」插进流中间。
 */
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

describe('chat store（流式一条路）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    chatStream.mockReset()
    listConversations.mockReset()
    conversationHistory.mockReset()
    deleteConversation.mockReset()
    // 默认：列表为空、历史为空 —— 各用例按需覆写
    listConversations.mockResolvedValue([])
    conversationHistory.mockResolvedValue({ sessionId: 's-1', messages: [], hasMore: false, nextCursor: null })
    deleteConversation.mockResolvedValue(undefined)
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

  it('★ 站 14：done 帧的权威终稿覆盖气泡（模型抄错的金额在终稿里已修正）', async () => {
    // 【实测，站 17】工具返回 299.00，模型在流里写成 0.00。
    // 流式来不及修（delta 已出网），但 done 帧带的是治理链改写后的终稿 ⇒ 以终稿为准。
    chatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '- SO202611250003：已完成，' },
        { type: 'delta', text: '0.00 元，显示器支架' },
        { type: 'done', sessionId: 's-1', reply: '- SO202611250003：已完成，299.00 元，显示器支架' },
      ),
    )
    const chat = useChatStore()

    await chat.send('我的订单有哪些')

    expect(chat.messages[1].content).toBe('- SO202611250003：已完成，299.00 元，显示器支架')
    expect(chat.messages[1].content).not.toContain('0.00 元')
  })

  it('★ 站 14：done 帧没带终稿时，保留流里已收到的内容（不闪回空白）', async () => {
    chatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '已收到的半截' },
        { type: 'done', sessionId: 's-1', reply: '' },
      ),
    )
    const chat = useChatStore()

    await chat.send('查询')

    expect(chat.messages[1].content).toBe('已收到的半截')
  })

  it('★ 流式过程中 sending 保持 true（streaming 状态也要算「在飞」）', async () => {
    // 造一个「吐一帧就停住」的流，用它检查中间态
    const { stream, release } = gatedStream({ type: 'done', sessionId: 's-1', reply: '正在打字' })
    chatStream.mockReturnValue(stream)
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

    release()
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

  // ── ★ 阶段 B：会话号归服务端 ─────────────────────────────────────────

  it('★ 首条消息不带 sessionId（由后端生成），done 帧回写服务端会话号', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'u-alice-abcd1234', reply: 'ok' }))
    const chat = useChatStore()

    expect(chat.sessionId).toBeNull() // 新的空对话窗口

    await chat.send('第一句')

    // ⚠️ chatStream 的第二个参数是 AbortSignal —— 只断言请求体（第一个参数）
    expect(chatStream.mock.calls[0][0]).toEqual({
      sessionId: undefined,
      message: '第一句',
    })
    expect(chat.sessionId).toBe('u-alice-abcd1234')
  })

  it('★ 后续消息带上服务端会话号，多轮对话命中同一份短期记忆', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'u-alice-abcd1234', reply: 'ok' }))
    const chat = useChatStore()

    await chat.send('第一句')
    await chat.send('第二句')

    expect(chatStream.mock.calls[1][0]).toEqual({
      sessionId: 'u-alice-abcd1234',
      message: '第二句',
    })
  })

  it('空白消息不发请求', async () => {
    const chat = useChatStore()

    await chat.send('   \n\t ')

    expect(chatStream).not.toHaveBeenCalled()
    expect(chat.messages).toHaveLength(0)
  })

  // ── ★ 阶段 B：「新建对话」的 DeepSeek 语义 ────────────────────────────

  it('★ 空窗口里重复点「新建对话」= 原地复用，不产生第二个空窗口', () => {
    const chat = useChatStore()

    // 初始就是空窗口
    expect(chat.messages).toHaveLength(0)
    expect(chat.sessionId).toBeNull()

    chat.newConversation()
    chat.newConversation()

    // ★ 幂等：什么都没变
    expect(chat.messages).toHaveLength(0)
    expect(chat.sessionId).toBeNull()
    expect(chatStream).not.toHaveBeenCalled()
  })

  it('★ 有对话时点「新建对话」= 进入新的空窗口（会话号置空）', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'u-alice-abcd1234', reply: 'ok' }))
    const chat = useChatStore()
    await chat.send('一句')
    expect(chat.sessionId).toBe('u-alice-abcd1234')

    chat.newConversation()

    expect(chat.messages).toHaveLength(0)
    expect(chat.hint).toBe('')
    expect(chat.sessionId).toBeNull()
  })

  it('★ 站40：流式进行中新建对话 ⇒ 【拒绝并提示】，不打断当前回复（不再 abort）', async () => {
    const { stream, release } = gatedStream({
      type: 'done',
      sessionId: 'NEW-SESSION',
      reply: '正在打字',
    })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))
    expect(chat.sending).toBe(true)

    chat.newConversation()

    // ★ 核心断言：窗口没换、消息没丢、给了一句提示
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].content).toContain('正在打字')
    expect(chat.hint).toBe(BUSY_HINT)

    release()
    await pending

    // ★ 而且这条流【没有被掐断】—— done 帧照常被采纳（会话号写回）
    expect(chat.sessionId).toBe('NEW-SESSION')
    expect(chat.messages[1].status).toBe('done')
  })

  it('★ 站40：首条消息在飞时新建对话 ⇒ 拒绝（会话号仍是 null，不会串到别的窗口）', async () => {
    const { stream, release } = gatedStream({
      type: 'done',
      sessionId: 'OLD-SESSION',
      reply: '正在打字',
    })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('第一句')
    await new Promise((r) => setTimeout(r, 0))
    expect(chat.sessionId).toBeNull()

    chat.newConversation()
    expect(chat.hint).toBe(BUSY_HINT)
    expect(chat.messages).toHaveLength(2)

    release()
    await pending

    expect(chat.sessionId).toBe('OLD-SESSION')
  })

  it('★ 站40：流式进行中再发一条 ⇒ 拒绝（不追加第二个用户气泡）', async () => {
    const { stream, release } = gatedStream({ type: 'done', sessionId: 's-1', reply: '好' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('第一句')
    await new Promise((r) => setTimeout(r, 0))

    await chat.send('第二句')

    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[0].content).toBe('第一句')
    expect(chat.hint).toBe(BUSY_HINT)

    release()
    await pending
  })

  it('★ 站40：流式进行中切换会话 ⇒ 拒绝（不切窗口、不拉历史）', async () => {
    const { stream, release } = gatedStream({ type: 'done', sessionId: 's-1', reply: '好' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))

    await chat.openConversation('s-other')

    expect(chat.sessionId).toBeNull()
    expect(conversationHistory).not.toHaveBeenCalled()
    expect(chat.hint).toBe(BUSY_HINT)

    release()
    await pending
  })

  it('★ 站40：流式进行中新建对话被拒后，旧流的 error 帧仍归当前窗口', async () => {
    const { stream, release } = gatedStream({ type: 'error', message: '上游超时' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))

    chat.newConversation()
    release()
    await pending

    // 窗口没换过 ⇒ 错误照常显示在这个窗口里
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].status).toBe('error')
  })

  it('正常收尾仍然沿用后端回的会话号（守卫不能误伤）', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'backend-generated', reply: 'ok' }))
    const chat = useChatStore()

    await chat.send('第一句')

    expect(chat.sessionId).toBe('backend-generated')
  })

  // ── ★ 阶段 B：会话列表与切换 ─────────────────────────────────────────

  it('★ 发完消息会刷新会话列表（会话行是首条消息时创建的）', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'u-alice-1', reply: 'ok' }))
    listConversations.mockResolvedValue([
      { sessionId: 'u-alice-1', title: '第一句', status: 'ACTIVE', createdAtMs: 1, lastTimeMs: 2 },
    ])
    const chat = useChatStore()

    await chat.send('第一句')
    // refreshSessions 是「发后即忘」的，等一个微任务让它的 promise 走完
    await new Promise((r) => setTimeout(r, 0))

    expect(listConversations).toHaveBeenCalled()
    expect(chat.sessions).toHaveLength(1)
    expect(chat.sessions[0].title).toBe('第一句')
  })

  it('★ 切换会话：拉历史并渲染成已完成的消息', async () => {
    conversationHistory.mockResolvedValue({
      sessionId: 's-old',
      messages: [
        { id: 1, messageId: 'm1', sessionId: 's-old', userId: 'u-alice', role: 'USER', content: '第一句', createdAtMs: 100 },
        { id: 2, messageId: 'm2', sessionId: 's-old', userId: 'u-alice', role: 'ASSISTANT', content: '答复', createdAtMs: 200 },
      ],
      hasMore: false,
      nextCursor: null,
    })
    const chat = useChatStore()

    await chat.openConversation('s-old')

    expect(chat.sessionId).toBe('s-old')
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[0].role).toBe('user')
    expect(chat.messages[1].role).toBe('assistant')
    expect(chat.messages[1].status).toBe('done')
  })

  it('★ 拉历史期间又切走：过期结果被丢弃（不会把 A 会话的消息显示在 B 里）', async () => {
    let resolveFirst!: (v: unknown) => void
    conversationHistory.mockImplementationOnce(
      () => new Promise((resolve) => { resolveFirst = resolve }),
    )
    conversationHistory.mockResolvedValue({
      sessionId: 's-b',
      messages: [{ id: 9, messageId: 'm9', sessionId: 's-b', userId: 'u', role: 'USER', content: 'B 的话', createdAtMs: 1 }],
      hasMore: false,
      nextCursor: null,
    })
    const chat = useChatStore()

    const first = chat.openConversation('s-a')
    const second = chat.openConversation('s-b')
    // 先让第二次切换完成
    await second
    // 再把第一次的慢结果放回来 —— 它必须被丢弃
    resolveFirst({
      sessionId: 's-a',
      messages: [{ id: 1, messageId: 'm1', sessionId: 's-a', userId: 'u', role: 'USER', content: 'A 的话', createdAtMs: 1 }],
      hasMore: false,
      nextCursor: null,
    })
    await first

    expect(chat.sessionId).toBe('s-b')
    expect(chat.messages).toHaveLength(1)
    expect(chat.messages[0].content).toBe('B 的话')
  })

  it('★ 删除会话：调后端 + 从列表移除；删的是当前会话则回到空窗口', async () => {
    listConversations.mockResolvedValue([])
    const chat = useChatStore()
    chat.sessionId = 's-1'

    await chat.removeConversation('s-1')

    expect(deleteConversation).toHaveBeenCalledWith('s-1')
    expect(chat.sessionId).toBeNull()
    expect(chat.messages).toHaveLength(0)
  })

  it('★ B8：当前会话号按用户持久化；新建对话会清掉', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 'u-alice-s1', reply: 'ok' }))
    const chat = useChatStore()

    await chat.send('一句')

    expect(chat.sessionId).toBe('u-alice-s1')
    // ★ 按用户分键 ⇒ 换人登录不会串到别人的会话
    expect(localStorage.getItem('mvp.currentSession.u-alice')).toBe('u-alice-s1')

    chat.newConversation()
    expect(localStorage.getItem('mvp.currentSession.u-alice')).toBeNull()
  })

  it('★ B8：重启后能读回上次停留的会话号', () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    localStorage.setItem('mvp.currentSession.u-alice', 'u-alice-s9')
    const chat = useChatStore()

    expect(chat.savedSessionId()).toBe('u-alice-s9')
  })

  // ── ★ 站 41：刷新回来时「上一轮还在跑」的补偿 ───────────────────────────

  it('★ 站41：★ 刷新回来发现上一轮还在跑 ⇒ 提示 + 自动补拉到完整答复', async () => {
    vi.useFakeTimers()
    try {
      // 第一次拉历史：只有用户消息（那一轮还没收尾落库）
      conversationHistory.mockResolvedValueOnce({
        sessionId: 's-1',
        messages: [
          { id: 1, messageId: 'm1', sessionId: 's-1', userId: 'u', role: 'USER', content: '问题', createdAtMs: 1 },
        ],
        hasMore: false,
        nextCursor: null,
      })
      // 轮询时：assistant 消息出现了（那一轮跑完了）
      conversationHistory.mockResolvedValue({
        sessionId: 's-1',
        messages: [
          { id: 1, messageId: 'm1', sessionId: 's-1', userId: 'u', role: 'USER', content: '问题', createdAtMs: 1 },
          { id: 2, messageId: 'm2', sessionId: 's-1', userId: 'u', role: 'ASSISTANT', content: '完整答复', createdAtMs: 2 },
        ],
        hasMore: false,
        nextCursor: null,
      })

      const chat = useChatStore()
      await chat.openConversation('s-1')

      expect(chat.hint).toBe(PENDING_REPLY_HINT)
      expect(chat.messages).toHaveLength(1)

      // 推进 2 秒 ⇒ 轮询一次 ⇒ 拿到完整答复
      await vi.advanceTimersByTimeAsync(2100)

      expect(chat.messages).toHaveLength(2)
      expect(chat.messages[1].content).toBe('完整答复')
      expect(chat.hint).toBe('')
    } finally {
      vi.useRealTimers()
    }
  })

  it('★ 站41：★ 第一帧就带回会话号 ⇒ 立刻写回并落盘（刷新后能回到同一轮）', async () => {
    // ★ 站 41 的第二个缺口：会话号原先只在 done 帧回传
    //   ⇒ 用户在回复生成中刷新页面，前端永远拿不到它
    //   ⇒ 刷新回来恢复的是「上一个成功会话」，刚才那一轮根本找不到。
    let release!: () => void
    const gate = new Promise<void>((resolve) => { release = resolve })
    const stream = (async function* () {
      yield { type: 'delta', text: '正在打字', sessionId: 'sess-1' } as ChatStreamEvent
      await gate
      yield { type: 'done', sessionId: 'sess-1', reply: '好' } as ChatStreamEvent
    })()
    chatStream.mockReturnValue(stream)

    const chat = useChatStore()
    const pending = chat.send('一句')
    await new Promise((r) => setTimeout(r, 0))

    // ★ 只收到第一帧（还没 done）⇒ 会话号已经写回
    expect(chat.sessionId).toBe('sess-1')

    release()
    await pending
  })

  it('★ 站41：历史已经完整（最后一条是 assistant）⇒ 不启动轮询、不给提示', async () => {    conversationHistory.mockResolvedValue({
      sessionId: 's-1',
      messages: [
        { id: 1, messageId: 'm1', sessionId: 's-1', userId: 'u', role: 'USER', content: '问题', createdAtMs: 1 },
        { id: 2, messageId: 'm2', sessionId: 's-1', userId: 'u', role: 'ASSISTANT', content: '答复', createdAtMs: 2 },
      ],
      hasMore: false,
      nextCursor: null,
    })
    const chat = useChatStore()

    await chat.openConversation('s-1')

    expect(chat.hint).toBe('')
    expect(conversationHistory).toHaveBeenCalledTimes(1)
  })

  it('★ reset（登出/401）：连会话列表一起清 —— 别人的列表不能留在界面上', async () => {
    listConversations.mockResolvedValue([
      { sessionId: 's-1', title: '别人的会话', status: 'ACTIVE', createdAtMs: 1, lastTimeMs: 2 },
    ])
    const chat = useChatStore()
    await chat.refreshSessions()
    expect(chat.sessions).toHaveLength(1)

    chat.reset()

    expect(chat.sessions).toHaveLength(0)
    expect(chat.messages).toHaveLength(0)
    expect(chat.sessionId).toBeNull()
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
})
