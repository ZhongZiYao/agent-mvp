import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { chatSync } from '@/api/chat'
import type { ChatMessage, MessageRole, MessageStatus } from '@/types/api'

/**
 * 聊天状态机 —— <b>同步一条路</b>。
 *
 * <p>改造前这个 store 是整个前端最复杂的文件（363 行）：WS 帧分发、幂等键、
 * 受理号、DUPLICATE 三条纪律、SSE 降级。全部砍掉后只剩「发出去 → 等答复 → 填进气泡」。
 *
 * <p><b>保留下来的两条纪律</b>（它们与接入方式无关）：
 * <ol>
 *   <li><b>先建两条气泡再发请求</b> —— 乐观更新，界面零延迟；</li>
 *   <li><b>只改响应式代理，不改原始对象</b> —— 见 {@link send} 里的注释，
 *       这是踩过的真坑。</li>
 * </ol>
 */
export const useChatStore = defineStore('chat', () => {
  const messages = ref<ChatMessage[]>([])
  /** 顶部提示条：放「整轮请求失败」这类需要被看见、但不属于某一条消息的事实。 */
  const hint = ref('')
  /**
   * 会话号：一次页面一个。
   *
   * <p>⚠️ <b>不能写死常量</b> —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
   * 写死等于让所有访客共用一份历史。
   */
  const sessionId = ref(newSessionId())

  /**
   * 是否还有请求在飞。
   *
   * <p><b>刻意做成派生值而不是手工维护的布尔</b>：「在飞」这个事实本来就写在
   * 每条助手气泡的 status 上，直接从那里算最准，不会漏并发。
   */
  const sending = computed(() =>
    messages.value.some((m) => m.role === 'assistant' && m.status === 'pending'),
  )

  /**
   * 发一条新消息。
   *
   * <p><b>⚠️ 这里的「原始对象 vs 响应式代理」是真踩过的坑</b>：
   * {@code append} 往 {@code messages.value} 里 push 的是<b>原始对象</b>，
   * 返回的也是原始对象；而 Vue 的响应式数组在 <b>读</b> 的时候才把元素包成代理。
   * 直接改原始对象 → <b>值变了但不触发更新</b>（探针实测：改代理 watch 响，改原对象不响）。
   *
   * <p>所以落库之后<b>必须用 {@link findById} 从 {@code messages.value} 里重新取一次</b>
   * —— 拿到的是代理，改它才会触发重渲染。
   */
  async function send(text: string): Promise<void> {
    const content = text.trim()
    if (!content) {
      return
    }
    hint.value = ''

    append('user', content, 'done')
    const placeholder = append('assistant', '', 'pending')

    try {
      const reply = await chatSync({ sessionId: sessionId.value, message: content })
      // 后端回话里带着生效的会话号（首次请求时后端生成的），以后续用它
      sessionId.value = reply.sessionId
      const target = findById(placeholder.id)
      if (target) {
        target.content = reply.reply
        target.status = 'done'
      }
    } catch (e) {
      const target = findById(placeholder.id)
      if (target) {
        target.status = 'error'
        target.content = e instanceof Error ? e.message : String(e)
      }
      hint.value = '请求失败，见上方气泡'
    }
  }

  /** 清空会话（只清界面，不动后端状态）。 */
  function clear(): void {
    messages.value = []
    hint.value = ''
    sessionId.value = newSessionId()
  }

  /** 按 id 从响应式数组里取 —— <b>拿到的是代理</b>，改它才触发重渲染。 */
  function findById(id: string): ChatMessage | undefined {
    return messages.value.find((m) => m.id === id)
  }

  /** 追加一条消息。返回的是<b>原始对象</b>，不是代理。 */
  function append(role: MessageRole, content: string, status: MessageStatus): ChatMessage {
    const message: ChatMessage = {
      id: `${role}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
      role,
      content,
      status,
      createdAt: Date.now(),
    }
    messages.value.push(message)
    return message
  }

  return {
    messages,
    hint,
    sessionId,
    sending,
    send,
    clear,
    // 导出给测试用：状态机是纯逻辑，测它比测整条链路精确得多
    findById,
  }
})

function newSessionId(): string {
  return `web-${Math.random().toString(36).slice(2, 10)}`
}
