import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { watch } from 'vue'
import type { ChatStreamEvent } from '@/types/api'

// vi.mock 会被提升到 import 之上，所以桩函数必须用 vi.hoisted 一起提升，
// 否则工厂里引用它会撞 TDZ。
const { chatStream, resumeChatStream, fetchActiveTurn, listConversations, conversationHistory, deleteConversation } =
  vi.hoisted(() => ({
    chatStream: vi.fn(),
    resumeChatStream: vi.fn(),
    fetchActiveTurn: vi.fn(),
    listConversations: vi.fn(),
    conversationHistory: vi.fn(),
    deleteConversation: vi.fn(),
  }))
vi.mock('@/api/chatStream', () => ({ chatStream, resumeChatStream, fetchActiveTurn }))
vi.mock('@/api/conversation', () => ({ listConversations, conversationHistory, deleteConversation }))

import { useChatStore, BUSY_HINT } from './chat'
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

/**
 * ★ 站 75：输入框草稿<b>按会话分</b>。
 *
 * <p>修的是这样一个真实缺陷：输入框的文本原先住在组件本地（{@code ChatInput.vue} 的 ref），
 * 而组件不认会话 ⇒ 切会话时那份草稿跟着走 ⇒ 可能把 A 会话的草稿发到 B 会话。</p>
 */
describe('★ 站 75：输入框草稿按会话分', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    chatStream.mockReset()
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: '好' }))
  })

  it('★ 各会话各有各的草稿；没写过的会话是空的', () => {
    const chat = useChatStore()
    chat.setDraft('s1', '11')
    chat.setDraft('s3', '22')

    expect(chat.draftFor('s1')).toBe('11')
    expect(chat.draftFor('s2')).toBe('')
    expect(chat.draftFor('s3')).toBe('22')
  })

  it('★ 新会话（sessionId=null）有自己的草稿，不与真实会话混', () => {
    const chat = useChatStore()
    chat.setDraft(null, '新窗口里打的字')

    expect(chat.draftFor(null)).toBe('新窗口里打的字')
    expect(chat.draftFor('s1')).toBe('')
  })

  it('★ 在已有会话里发送 ⇒ 清掉【那个会话】的草稿，其它会话的草稿不动', async () => {
    const chat = useChatStore()
    chat.sessionId = 's1'
    chat.setDraft('s1', '发出去的内容')
    chat.setDraft('s3', '另一个会话没发的内容')

    await chat.send('发出去的内容')

    expect(chat.draftFor('s1')).toBe('')
    expect(chat.draftFor('s3')).toBe('另一个会话没发的内容')
  })

  it('★ 在新会话窗口里发送 ⇒ 清掉「新会话」的草稿', async () => {
    const chat = useChatStore()
    chat.setDraft(null, '发出去的内容')
    chat.setDraft('s3', '另一个会话没发的内容')

    await chat.send('发出去的内容')

    expect(chat.draftFor(null)).toBe('')
    expect(chat.draftFor('s3')).toBe('另一个会话没发的内容')
  })

  it('★ 新会话拿到服务端会话号后，草稿跟着搬过去（不留在「新会话」里）', async () => {
    const chat = useChatStore()
    chat.setDraft(null, '还没发出去的草稿')

    await chat.send('hello')

    // 服务端给了会话号 ⇒ 草稿应已搬到该会话下
    expect(chat.sessionId).toBe('s-1')
    expect(chat.draftFor('s-1')).toBe('')
    expect(chat.draftFor(null)).toBe('')
  })
})

describe('chat store（流式一条路）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    chatStream.mockReset()
    resumeChatStream.mockReset()
    fetchActiveTurn.mockReset()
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

  it('★ 站42：★ 流式进行中新建对话 ⇒ 【允许换窗口】（那一轮在后台跑完，用户在这里发消息会被拒）', async () => {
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

    // ★ 新语义：允许换窗口（不提示「有会话进行中」—— 那条提示只在【发消息被拒】时出现）
    expect(chat.messages).toHaveLength(0)
    expect(chat.sessionId).toBeNull()
    expect(chat.hint).toBe('')

    release()
    await pending

    // ★ 旧流的帧属于旧窗口 ⇒ 不写进新窗口（代数守卫）
    expect(chat.messages).toHaveLength(0)
    expect(chat.sessionId).toBeNull()
  })

  it('★ 站42：首条消息在飞时新建对话 ⇒ 允许换窗口（会话号仍是 null）', async () => {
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
    // ★ 新语义：换窗口（不提示、不拦截）
    expect(chat.hint).toBe('')
    expect(chat.messages).toHaveLength(0)

    release()
    await pending

    expect(chat.sessionId).toBeNull()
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

  it('★ 站42：流式进行中切换会话 ⇒ 允许切换（那一轮在后台跑完并落库）', async () => {
    const { stream, release } = gatedStream({ type: 'done', sessionId: 's-1', reply: '好' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))

    conversationHistory.mockResolvedValue({
      sessionId: 's-other',
      messages: [{ id: 9, messageId: 'm9', sessionId: 's-other', userId: 'u', role: 'USER', content: '别的话', createdAtMs: 1 }],
      hasMore: false,
      nextCursor: null,
    })
    await chat.openConversation('s-other')

    // ★ 新语义：切过去了（不提示、不拦截）
    expect(chat.sessionId).toBe('s-other')
    expect(chat.hint).toBe('')

    release()
    await pending
  })

  it('★ 站42：不换窗口时，旧流的 error 帧仍归当前窗口', async () => {
    const { stream, release } = gatedStream({ type: 'error', message: '上游超时' })
    chatStream.mockReturnValue(stream)
    const chat = useChatStore()

    const pending = chat.send('查询')
    await new Promise((r) => setTimeout(r, 0))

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

  // ── ★ 站 42：并发拒绝时的「提示 + 重试」入口 ────────────────────────────

  it('★ 站42：★ 后端拒绝（11003）⇒ 提示与【重试】落在用户发出的那条消息上', async () => {
    chatStream.mockReturnValue(streamOf({
      type: 'error',
      message: '已有一个会话正在进行中，请等它回复完再发起新的会话',
    }))
    const chat = useChatStore()

    await chat.send('我的订单到哪了')

    expect(chat.messages).toHaveLength(1)
    expect(chat.messages[0].role).toBe('user')
    expect(chat.messages[0].retryable).toBe(true)
    expect(chat.messages[0].retryHint).toContain('正在进行中')
    expect(chat.hint).toContain('正在进行中')
  })

  it('★ 站42：点「重试」⇒ 把那条消息重新发一次', async () => {
    chatStream.mockReturnValue(streamOf({ type: 'done', sessionId: 's-1', reply: '好' }))
    const chat = useChatStore()

    await chat.send('我的订单到哪了')
    const first = chat.messages[0]
    first.retryable = true

    await chat.retry(first.id)

    expect(chatStream).toHaveBeenCalledTimes(2)
    // 重试后是一条新消息（内容相同）
    expect(chat.messages[0].content).toBe('我的订单到哪了')
    expect(chat.messages[0].retryable).toBeFalsy()
  })

  // ── ★ 站 41：刷新回来时「上一轮还在跑」的补偿 ───────────────────────────

  it('★ 站42：★ 刷新后【续订】正在进行的同一轮 ⇒ 接着流，不是重新拉历史', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    // ★ 刷新前留下的记账：turn 号 + 游标 + 已经显示出来的正文
    localStorage.setItem('mvp.activeTurn.u-alice', JSON.stringify({
      turnId: 'turn-1',
      sessionId: 's-1',
      lastEventId: 7,
      text: '已经显示的部分',
    }))
    // 续订：服务端把 lastEventId 之后的帧重放 + 接上实时推送
    resumeChatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '接着写的', id: '8', turnId: 'turn-1' } as ChatStreamEvent,
        { type: 'done', sessionId: 's-1', reply: '已经显示的部分接着写的', id: '9' } as ChatStreamEvent,
      ),
    )

    const chat = useChatStore()
    const restored = await chat.restoreActiveTurn()

    expect(restored).toBe(true)
    expect(resumeChatStream).toHaveBeenCalledWith('turn-1', 7, expect.anything())
    // ★ 已显示的正文 + 续订来的增量 = 完整内容
    expect(chat.messages).toHaveLength(1)
    expect(chat.messages[0].content).toBe('已经显示的部分接着写的')
    expect(chat.messages[0].status).toBe('done')
    // 这一轮结束了 ⇒ 记账清掉
    expect(localStorage.getItem('mvp.activeTurn.u-alice')).toBeNull()
  })

  it('★ 站44：★ 终稿与流式内容一致 ⇒ 不整块替换（避免「像输出了两遍」）', async () => {
    chatStream.mockReturnValue(streamOf(
      { type: 'delta', text: '完整答复' } as ChatStreamEvent,
      { type: 'done', sessionId: 's-1', reply: '完整答复' } as ChatStreamEvent,
    ))
    const chat = useChatStore()

    await chat.send('问题')

    // ★ 气泡内容就是流式累积的那份（没有被终稿整块重写）
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].content).toBe('完整答复')
  })

  it('★ 站44：★ 终稿与流式内容【不一致】⇒ 以终稿为准（站 14 的立意：用户所见 == 落库）', async () => {
    chatStream.mockReturnValue(streamOf(
      { type: 'delta', text: '金额 0.00' } as ChatStreamEvent,
      { type: 'done', sessionId: 's-1', reply: '金额 299.00' } as ChatStreamEvent,
    ))
    const chat = useChatStore()

    await chat.send('多少钱')

    expect(chat.messages[1].content).toBe('金额 299.00')
  })

  it('★ 站44：★ 这一轮【已经跑完并落库】⇒ 刷新后只显示历史那一份（不再补一个续订气泡）', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    // 有 turn 账（第一帧到过了）
    localStorage.setItem('mvp.activeTurn.u-alice', JSON.stringify({
      turnId: 'turn-1',
      sessionId: 's-1',
      lastEventId: 7,
      text: '已经显示的部分',
    }))
    // ★ 历史里【已经有这一轮的完整答复】⇒ 这一轮已经跑完并落库了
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
    await chat.restoreActiveTurn()

    // ★ 只剩历史里那一份（不是两份）
    expect(chat.messages).toHaveLength(2)
    expect(chat.messages[1].content).toBe('完整答复')
    expect(resumeChatStream).not.toHaveBeenCalled()
  })

  it('★ 站43：★ 第一帧还没来就刷新 ⇒ 问后端「那一轮还在吗」⇒ 在 ⇒ 从头续订', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    // ★ 只有「我刚发了一条」的记账（第一帧还没来 ⇒ 没有 turn 账）
    localStorage.setItem('mvp.pendingRequest.u-alice', JSON.stringify({
      startedAt: Date.now(),
      text: '我的订单到哪了',
    }))
    // 后端说：这一轮还在跑
    fetchActiveTurn.mockResolvedValue({ turnId: 'turn-9', sessionId: 's-9' })
    conversationHistory.mockResolvedValue({
      sessionId: 's-9',
      messages: [
        { id: 1, messageId: 'm1', sessionId: 's-9', userId: 'u', role: 'USER', content: '我的订单到哪了', createdAtMs: 1 },
      ],
      hasMore: false,
      nextCursor: null,
    })
    // 续订：从头重放（lastEventId = 0）
    resumeChatStream.mockReturnValue(
      streamOf(
        { type: 'delta', text: '正在查', id: '1', turnId: 'turn-9' } as ChatStreamEvent,
        { type: 'done', sessionId: 's-9', reply: '正在查', id: '2' } as ChatStreamEvent,
      ),
    )

    const chat = useChatStore()
    const restored = await chat.restoreActiveTurn()

    expect(restored).toBe(true)
    expect(fetchActiveTurn).toHaveBeenCalled()
    expect(resumeChatStream).toHaveBeenCalledWith('turn-9', 0, expect.anything())
    // ★ 用户那条消息（已落库）没丢
    expect(chat.messages[0].content).toBe('我的订单到哪了')
    expect(chat.messages[1].content).toBe('正在查')
    expect(chat.sessionId).toBe('s-9')
  })

  it('★ 站43：后端说没有在跑 ⇒ 清掉记账、不打扰用户', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    localStorage.setItem('mvp.pendingRequest.u-alice', JSON.stringify({
      startedAt: Date.now(),
      text: '我的订单到哪了',
    }))
    fetchActiveTurn.mockResolvedValue(null)

    const chat = useChatStore()
    const restored = await chat.restoreActiveTurn()

    expect(restored).toBe(false)
    expect(resumeChatStream).not.toHaveBeenCalled()
    expect(localStorage.getItem('mvp.pendingRequest.u-alice')).toBeNull()
  })

  it('★ 站42：没有进行中的 turn ⇒ 刷新后不做任何续订（不打扰用户）', async () => {
    const auth = useAuthStore()
    auth.user = { userId: 'u-alice', username: 'alice' }
    const chat = useChatStore()

    const restored = await chat.restoreActiveTurn()

    expect(restored).toBe(false)
    expect(resumeChatStream).not.toHaveBeenCalled()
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
