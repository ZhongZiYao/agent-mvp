import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import MemoryView from './MemoryView.vue'

/**
 * ★ 站 32 阶段十：<b>长期记忆面板的加载时机</b>。
 *
 * <p><b>为什么单独测它</b>：面板是<b>常驻挂载</b>的（{@code <MemoryView :open="memoryOpen">}，
 * 不是 v-if）⇒ 组件的 {@code onMounted} 发生在「面板还没打开」的时候。
 * 原来把加载写在 {@code onMounted} 里 ⇒ <b>永远不加载</b>
 * ⇒ 用户看到的永远是「还没有记下任何长期偏好」，「清空全部」也因为列表空而被禁用
 * ⇒ <b>用户根本看不到自己已有的记忆</b>。</p>
 *
 * <p>★ 同一类坑站 11 在 {@code App.vue} 已经踩过一次（登录发生在挂载之后，
 * onMounted 不重跑 ⇒ 侧栏永远不加载）⇒ 这条用例就是防它再犯。</p>
 */
// ★ vi.mock 必须放在模块顶层（vitest 会把它提升到最前面）
const { listMemories } = vi.hoisted(() => ({ listMemories: vi.fn() }))

vi.mock('@/api/memory', () => ({
  listMemories,
  deleteMemory: vi.fn(),
  clearAllMemories: vi.fn(),
}))

describe('MemoryView', () => {
  function mountPanel() {
    return mount(MemoryView, { props: { open: false } })
  }

  // ★ mock 是模块级的 ⇒ 每个用例前要把「调了几次」清零（否则用例之间互相污染）
  beforeEach(() => {
    listMemories.mockClear()
  })

  it('★ 面板关闭时不发请求', async () => {
    listMemories.mockResolvedValue([])
    mountPanel()
    await flushPromises()

    expect(listMemories).not.toHaveBeenCalled()
  })

  it('★★ 面板打开时必须加载记忆并渲染出来（这是用户唯一能看到记忆的入口）', async () => {
    listMemories.mockResolvedValue([
      {
        id: '1',
        content: '只接受电子发票',
        sourceType: 'FLUSH',
        sourceMessageId: 'm1',
        expressedAt: null,
        createdAt: null,
      },
    ])
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.setProps({ open: true })
    await flushPromises()

    expect(listMemories).toHaveBeenCalled()
    expect(wrapper.text()).toContain('只接受电子发票')
    expect(wrapper.text()).not.toContain('还没有记下任何长期偏好')
  })

  it('★★ 每次重新打开都要重新拉一次（刚记下的记忆要立刻能看到）', async () => {
    listMemories.mockResolvedValue([])
    const wrapper = mountPanel()
    await flushPromises()

    await wrapper.setProps({ open: true })
    await flushPromises()
    await wrapper.setProps({ open: false })
    await wrapper.setProps({ open: true })
    await flushPromises()

    expect(listMemories).toHaveBeenCalledTimes(2)
  })

  it('★ 列表为空时「清空全部」不可点；有记忆时可点（用户要能擦掉）', async () => {
    listMemories.mockResolvedValue([])
    const wrapper = mountPanel()
    await wrapper.setProps({ open: true })
    await flushPromises()

    const clearButton = wrapper.findAll('button').find((b) => b.text().includes('清空全部'))
    expect(clearButton).toBeDefined()
    expect(clearButton?.attributes('disabled')).toBeDefined()

    listMemories.mockResolvedValue([
      {
        id: '1',
        content: '只接受电子发票',
        sourceType: 'FLUSH',
        sourceMessageId: 'm1',
        expressedAt: null,
        createdAt: null,
      },
    ])
    await wrapper.setProps({ open: false })
    await wrapper.setProps({ open: true })
    await flushPromises()

    const enabled = wrapper.findAll('button').find((b) => b.text().includes('清空全部'))
    expect(enabled?.attributes('disabled')).toBeUndefined()
  })
})
