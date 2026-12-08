import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { chatStream } from '@/api/chatStream'
import type { ChatMessage, MessageRole, MessageStatus } from '@/types/api'

/**
 * 聊天状态机 —— <b>流式一条路</b>（站 6）。
 *
 * <h3>流式与同步的差异</h3>
 * <table border="1">
 *   <caption>两条出口的差异</caption>
 *   <tr><th></th><th>同步</th><th>流式</th></tr>
 *   <tr><td>答复来源</td><td>一次性拿到完整字符串</td><td>逐片增量拼接</td></tr>
 *   <tr><td>中间状态</td><td>pending → done</td><td>pending → <b>streaming</b> → done</td></tr>
 *   <tr><td>失败</td><td>抛错</td><td>可能已吐了半截 ⇒ <b>保留已收到的内容并标 error</b></td></tr>
 * </table>
 *
 * <h3>⚠️ 流式独有的两个坑</h3>
 * <ol>
 *   <li><b>「在飞」不能只看 status === 'pending'</b>：流式过程中气泡是
 *       {@code streaming}，如果 sending 只认 pending，流式请求<b>不会禁用输入框</b> ——
 *       用户能在上一条还在打字时再发一条，两条流会交叉污染同一个气泡。</li>
 *   <li><b>失败时不能清空已收到的内容</b>：用户已经看到了半截答复，
 *       清空会让界面「闪回空白」。正确做法是保留内容 + 追加错误说明 + 标 error。</li>
 * </ol>
 *
 * <p><b>保留下来的两条纪律</b>（与接入方式无关）：
 * <ol>
 *   <li>先建两条气泡再发请求（乐观更新，界面零延迟）；</li>
 *   <li>只改响应式代理，不改原始对象（见 {@link send} 的注释，踩过的真坑）。</li>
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
   * 写死等于所有访客共用一份历史。
   */
  const sessionId = ref(newSessionId())

  /**
   * 是否还有请求在飞。
   *
   * <p><b>刻意做成派生值而不是手工维护的布尔</b>：「在飞」这个事实本来就写在
   * 每条助手气泡的 status 上，直接从那里算最准，不会漏并发。</p>
   *
   * <p>⚠️ <b>流式路径下必须同时认 'streaming'</b>：只认 'pending' 的话，
   * 打字过程中 sending 会变 false，输入框提前解锁。</p>
   */
  const sending = computed(() =>
    messages.value.some(
      (m) => m.role === 'assistant' && (m.status === 'pending' || m.status === 'streaming'),
    ),
  )

  /**
   * 发一条新消息（流式）。
   *
   * <p><b>⚠️ 这里的「原始对象 vs 响应式代理」是真踩过的坑</b>：
   * {@code append} 往 {@code messages.value} 里 push 的是<b>原始对象</b>，
   * 返回的也是原始对象；而 Vue 的响应式数组在 <b>读</b>的时候才把元素包成代理。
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

    // ★ 站 9 竞态守卫：本轮请求「属于哪个会话」在发起那一刻就定死。
    // 流式是异步的，clear() 可能在流还没收尾时把会话号换掉 ——
    // 之后到达的帧一律按「过期」处理：不改会话号、不写提示条、不进气泡。
    // 【实测】改造前旧流的 done 帧会把新会话号改回旧号（回归用例见 chat.test.ts）。
    const requestSessionId = sessionId.value
    const stale = (): boolean => sessionId.value !== requestSessionId

    append('user', content, 'done')
    const placeholder = append('assistant', '', 'pending')

    try {
      for await (const event of chatStream({ sessionId: requestSessionId, message: content })) {
        // 会话号已经被 clear() 换掉 ⇒ 这条流属于旧会话，整帧丢弃。
        // 用 continue 而不是 break：让流读完、正常收尾，不留半开连接。
        if (stale()) {
          continue
        }
        if (event.type === 'delta') {
          const target = findById(placeholder.id)
          if (target) {
            // 逐片拼接 —— 这就是打字机效果的来源
            target.content += event.text
            target.status = 'streaming'
          }
        } else if (event.type === 'done') {
          // 后端回话里带着生效的会话号（首次请求时后端生成的），以后续用它
          if (event.sessionId) {
            sessionId.value = event.sessionId
          }
          const target = findById(placeholder.id)
          if (target) {
            target.status = 'done'
            // ⚠️ 用流里累积的内容，不覆盖 —— done 帧的 reply 是完整答复，
            //    但 delta 拼出来的内容才是用户实际看到的。
            //    只有在气泡还空时（模型没吐 delta）才用 reply 兜底。
            if (!target.content) {
              target.content = event.reply
            }
          }
        } else if (event.type === 'error') {
          const target = findById(placeholder.id)
          if (target) {
            target.status = 'error'
            // ⚠️ 保留已收到的内容 —— 用户已经看到半截了，清空会闪回空白
            target.content += (target.content ? '\n' : '') + `[流式错误] ${event.message}`
          }
          hint.value = '请求失败，见上方气泡'
        }
      }
    } catch (e) {
      const target = findById(placeholder.id)
      if (target) {
        target.status = 'error'
        target.content +=
          (target.content ? '\n' : '') + `[请求失败] ${e instanceof Error ? e.message : String(e)}`
      }
      // ★ 同样要守卫：catch 在循环之外，continue 管不到它
      if (!stale()) {
        hint.value = '请求失败，见上方气泡'
      }
    }
  }

  /**
   * 清空会话（只清界面，不动后端状态）。
   *
   * <p>★ 站 9：<b>允许在流式进行中调用</b> —— 换号之后，旧流到达的帧会被
   * {@link send} 里的竞态守卫整帧丢弃（不改会话号、不写提示条）。
   * 改造前旧流的 done 帧会把新会话号改回旧号（实测打红，见 chat.test.ts）。
   *
   * <p>⚠️ <b>旧流在后端仍然占着并发槽位</b>：前端没有取消机制，
   * 要等模型自己收尾（{@code /api/chat/stream} 的租约在流结束时才释放）。
   */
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
