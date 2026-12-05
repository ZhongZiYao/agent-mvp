import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { watch } from 'vue'
import type { ChatReply } from '@/types/api'

// vi.mock 会被提升到 import 之上，所以桩函数必须用 vi.hoisted 一起提升，
// 否则工厂里引用它会撞 TDZ。
const { chatSync } = vi.hoisted(() => ({ chatSync: vi.fn() }))
vi.mock('@/api/chat', () => ({ chatSync }))

import { useChatStore } from './chat'

function reply(sessionId: string, text: string): ChatReply {
  return { sessionId, reply: text }
}

describe('chat store（同步一条路）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    chatSync.mockReset()
  })

  it('发送时先建两条气泡（用户 + 助手占位），再发请求', async () => {
    chatSync.mockResolvedValue(reply('s-1', '已签收'))
    const chat = useChatStore()

    const pending = chat.send('我的订单到哪了')
    // 请求还没 resolve，占位气泡就已经在了 —— 乐观更新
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

  it('会话号沿用后端返回的那一个（首次请求由后端生成）', async () => {
    chatSync.mockResolvedValue(reply('backend-generated', 'ok'))
    const chat = useChatStore()
    const before = chat.sessionId

    await chat.send('第一句')

    expect(chat.sessionId).toBe('backend-generated')
    expect(chat.sessionId).not.toBe(before)
  })

  it('后续请求带上同一个 sessionId，多轮对话命中同一份短期记忆', async () => {
    chatSync.mockResolvedValue(reply('s-1', 'ok'))
    const chat = useChatStore()

    await chat.send('第一句')
    await chat.send('第二句')

    expect(chatSync).toHaveBeenNthCalledWith(1, { sessionId: expect.any(String), message: '第一句' })
    expect(chatSync).toHaveBeenNthCalledWith(2, { sessionId: 's-1', message: '第二句' })
  })

  it('请求失败时助手气泡标 error 并带上原因，不抛给调用方', async () => {
    chatSync.mockRejectedValue(new Error('同步聊天失败：HTTP 500'))
    const chat = useChatStore()

    await expect(chat.send('会失败的一句')).resolves.toBeUndefined()

    expect(chat.messages[1].status).toBe('error')
    expect(chat.messages[1].content).toContain('HTTP 500')
    expect(chat.hint).not.toBe('')
    expect(chat.sending).toBe(false)
  })

  it('空白消息不发请求', async () => {
    const chat = useChatStore()

    await chat.send('   \n\t ')

    expect(chatSync).not.toHaveBeenCalled()
    expect(chat.messages).toHaveLength(0)
  })

  it('clear 清空气泡并换一个新会话号', async () => {
    chatSync.mockResolvedValue(reply('s-1', 'ok'))
    const chat = useChatStore()
    await chat.send('一句')
    const before = chat.sessionId

    chat.clear()

    expect(chat.messages).toHaveLength(0)
    expect(chat.hint).toBe('')
    expect(chat.sessionId).not.toBe(before)
  })

  it('findById 返回的是响应式句柄 —— 改它会触发依赖更新', async () => {
    chatSync.mockResolvedValue(reply('s-1', 'ok'))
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
})
