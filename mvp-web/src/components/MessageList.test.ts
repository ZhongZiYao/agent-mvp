import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import MessageList from './MessageList.vue'
import type { ChatMessage } from '@/types/api'

/**
 * 消息列表的组件测试。
 *
 * <p><b>为什么单独测它</b>：站 8 的界面重构给消息列表加了「空状态引导卡片」
 * （ChatGPT 的 Prompt Starters 模式）—— 点一下直接发消息。
 * <b>这条交互如果不测</b>，重构后最容易出现「卡片显示了但点了没反应」。</p>
 */
describe('MessageList', () => {
  function userMessage(content: string): ChatMessage {
    return { id: 'u1', role: 'user', content, status: 'done', createdAt: 1 }
  }

  it('空状态时展示引导卡片，且每张卡都带可发送的文本', () => {
    const wrapper = mount(MessageList, { props: { messages: [] } })

    const starters = wrapper.findAll('.starter')
    expect(starters.length).toBeGreaterThan(0)
    expect(starters.length).toBe(3)

    // 每张卡片都必须有文本 —— 没有文本的卡片点了也不知道要发什么
    for (const starter of starters) {
      expect(starter.find('.starter-text').text().trim().length).toBeGreaterThan(0)
    }
  })

  it('点击引导卡片时抛 pick 事件，带上卡片里的文本', async () => {
    const wrapper = mount(MessageList, { props: { messages: [] } })

    const first = wrapper.findAll('.starter')[0]
    const expected = first.find('.starter-text').text().trim()

    await first.trigger('click')

    const events = wrapper.emitted('pick')
    expect(events).toBeTruthy()
    expect(events![0]).toEqual([expected])
  })

  it('有消息时不显示空状态', () => {
    const wrapper = mount(MessageList, {
      props: { messages: [userMessage('你好')] },
    })

    expect(wrapper.find('.empty').exists()).toBe(false)
    expect(wrapper.findAll('.starter').length).toBe(0)
  })

  it('每条消息都渲染成气泡', () => {
    const wrapper = mount(MessageList, {
      props: { messages: [userMessage('第一条'), { ...userMessage('第二条'), id: 'u2' }] },
    })

    expect(wrapper.findAllComponents({ name: 'MessageBubble' }).length).toBe(2)
  })
})
