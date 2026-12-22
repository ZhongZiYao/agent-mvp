import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import { chatStream, fetchActiveTurn, resumeChatStream } from '@/api/chatStream'
import {
  conversationHistory,
  deleteConversation,
  listConversations,
  type ConversationSummary,
} from '@/api/conversation'
import type { HistoryMessage } from '@/api/session'
import type { ChatMessage, MessageRole, MessageStatus } from '@/types/api'
import { useAuthStore } from './auth'

/**
 * 聊天状态机 —— <b>流式一条路</b>（站 6）。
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
 * <h3>★ 站 11 阶段 B：会话模型</h3>
 * <ul>
 *   <li><b>不预创建空会话</b>：{@code sessionId === null} 表示「新的空对话窗口」，
 *       会话由后端在第一条消息到达时创建，done 帧把服务端生成的会话号回写进来；</li>
 *   <li><b>「新建对话」幂等</b>：已经在空窗口时再点，什么都不做（DeepSeek 语义）；</li>
 *   <li><b>竞态守卫用代数（generation）而不是会话号</b>：首条消息时两者都是 null，
 *       比会话号会误判成「没变」⇒ 旧流的 done 帧会把会话号写回这个空窗口。</li>
 * </ul>
 *
 * <h3>★ 站 40：一次只允许一个对话在进行中</h3>
 * <p>用户实测：<b>连续快速新建多个对话再提问</b>，只有最后一个完整，
 * 其余对话的回复都停在半截 ⇒ 旧行为是「新建对话 / 切会话时把在飞的流 abort 掉」。</p>
 * <p>现在改成：<b>同一个对话里不并发发第二条</b>（直接给一句提示）；
 * 跨标签页/多端的情形由<b>后端的单用户并发上限 = 1</b>兜底（后来的请求被拒）。</p>
 *
 * <h3>★ 站 42：刷新后接回「正在进行的同一轮」（业界的标准做法）</h3>
 * <p>后端把每一轮问答记成<b>一条只追加的事件日志（turn）</b>，每帧带 SSE 的 {@code id:}；
 * 前端记住 {@code (turnId, lastEventId, 已显示的正文)}，刷新后凭它
 * <b>续订</b>（服务端重放它之后的帧 + 接上实时推送）⇒ 用户看到的是「接着流」，
 * 而不是「重新拉历史看到最终答复」。</p>
 * <p>而「另开一个会话去发消息」是允许的：那一轮还在跑 ⇒ 后端拒绝（11003）
 * ⇒ 前端在<b>那条已发出的消息</b>上给提示 + <b>重试按钮</b>（业界同款交互）。</p>
 */
/**
 * ★ 站 40：会话正在回复时的统一提示。
 *
 * <p>为什么是「拒绝」而不是「打断」：旧行为（abort 在飞的流）会让上一条回复
 * <b>停在半截</b>（用户实测截图：三个对话里两个半截）⇒ 用户以为是系统抽风。
 * 现在明说「等它回复完」，交互就符合直觉了。</p>
 */
export const BUSY_HINT = '当前会话正在回复中，请等它回复完再继续'

/**
 * ★ 站 41：刷新回来时发现「上一轮还在跑」的提示。
 *
 * <p>站 41 之后那一轮不会被掐断（后端照常跑完并落库完整答复），
 * 这里守着它跑完 ⇒ 用户刷新后不用手动再刷一次。</p>
 */
export const PENDING_REPLY_HINT = '上一轮还在回复中，完成后会自动显示完整答复'

export const useChatStore = defineStore('chat', () => {
  const messages = ref<ChatMessage[]>([])
  /** 顶部提示条：放「整轮请求失败」这类需要被看见、但不属于某一条消息的事实。 */
  const hint = ref('')
  /**
   * 当前会话号 —— <b>{@code null} = 新的空对话窗口</b>（不预创建空会话）。
   *
   * <p>⚠️ <b>不能写死常量</b> —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
   * 写死等于所有访客共用一份历史。也不能由前端自造（站 11 之前就是自造
   * {@code web-xxxx}）：会话号归服务端管，前端只在 done 帧里接收它。</p>
   */
  const sessionId = ref<string | null>(null)
  /** 侧栏会话列表（按最近活跃倒序）。 */
  const sessions = ref<ConversationSummary[]>([])
  const sessionsLoading = ref(false)

  /**
   * ★ 站 75：<b>输入框草稿（按会话分）</b>。
   *
   * <p><b>为什么必须按会话</b>：输入框里的内容是「用户正在为<b>某个会话</b>起草的消息」。
   * 切到别的会话还带着它 ⇒ 轻则内容被误看到，重则<b>把 A 的草稿发到 B</b>。
   * 之前草稿住在组件本地（{@code ChatInput.vue} 的一个 ref）⇒ 切会话时组件不重建，
   * 内容就跟着走了 —— 这是一个真实的前端数据一致性缺陷。</p>
   *
   * <p><b>为什么放 store 而不是组件</b>：组件本地 ⇒ 组件卸载（切视图/刷新）就没了；
   * 而草稿是<b>用户的数据</b>，应当跟会话一样由 store 持有。</p>
   */
  const drafts = ref<Record<string, string>>({})

  /** 新会话（{@code sessionId === null}）的草稿键。 */
  const NEW_DRAFT_KEY = '__new__'

  /** 草稿键：会话号；新会话用固定键。 */
  function draftKey(sid: string | null | undefined): string {
    return sid ? sid : NEW_DRAFT_KEY
  }

  /** 取某会话的草稿（没有就是空串）。 */
  function draftFor(sid: string | null | undefined): string {
    return drafts.value[draftKey(sid)] ?? ''
  }

  /** 写某会话的草稿（空串 ⇒ 清掉这一条，不留空壳）。 */
  function setDraft(sid: string | null | undefined, value: string): void {
    const key = draftKey(sid)
    if (!value) {
      const next: Record<string, string> = {}
      for (const [k, v] of Object.entries(drafts.value)) {
        if (k !== key) {
          next[k] = v
        }
      }
      drafts.value = next
      return
    }
    drafts.value = { ...drafts.value, [key]: value }
  }

  /**
   * ★ 竞态守卫：单调递增的代数。
   *
   * <p>每次「本轮请求属于谁」发生变化（发消息 / 新建对话 / 切换会话）就加一。
   * 在飞的流回来时先比对代数，不一致就整帧丢弃 —— 不改会话号、不写提示条、不进气泡。</p>
   *
   * <p><b>为什么不用会话号比对</b>：首条消息时 {@code sessionId} 是 null，
   * 用户在这时点「新建对话」它<b>还是</b> null ⇒ 会话号比对误判为「没变」，
   * 旧流的 done 帧就会把旧会话号写进这个新的空窗口。</p>
   */
  let generation = 0

  /** 当前在飞的流 —— 「新建对话」时用它 abort（顺带让后端早点释放并发槽位）。 */
  let inflight: AbortController | null = null

  /**
   * ★ 阶段 B8：当前会话号持久化 —— <b>刷新后回到同一个会话</b>。
   *
   * <p>按用户分键存放（{@code mvp.currentSession.<userId>}）：
   * 换人登录时不会串到别人的会话。</p>
   */
  const STORAGE_PREFIX = 'mvp.currentSession.'

  function storageKey(): string | null {
    const userId = useAuthStore().user?.userId
    return userId ? STORAGE_PREFIX + userId : null
  }

  /** 记住当前会话号（sessionId 为 null 时清掉）。 */
  function persistCurrentSession(): void {
    const key = storageKey()
    if (!key) {
      return
    }
    if (sessionId.value) {
      localStorage.setItem(key, sessionId.value)
    } else {
      localStorage.removeItem(key)
    }
  }

  /** 读回上次停留的会话号（启动时用）。 */
  function savedSessionId(): string | null {
    const key = storageKey()
    return key ? localStorage.getItem(key) : null
  }

  // ── ★ 站 42：进行中的 turn 记账（刷新后接回用的）────────────────────────
  /** 进行中的那一轮：turn 号 + 会话号 + 已收到的最大事件 id + 已显示的正文。 */
  interface ActiveTurn {
    turnId: string
    sessionId: string
    lastEventId: number
    text: string
  }

  /** 进行中的 turn（内存态）。 */
  let activeTurn: ActiveTurn | null = null
  /** 上次写 localStorage 的时刻（节流用：流式期间每帧都写太频繁）。 */
  let lastTurnPersistAt = 0

  /** activeTurn 的 storage key（按用户分键 ⇒ 换人登录不串）。 */
  function activeTurnKey(): string | null {
    const userId = useAuthStore().user?.userId
    return userId ? 'mvp.activeTurn.' + userId : null
  }

  /** 记录进行中的 turn（收到带 turnId 的帧时）。 */
  function rememberTurn(turnId: string, sessionId: string, eventId: number, text: string): void {
    activeTurn = { turnId, sessionId, lastEventId: eventId, text }
    const key = activeTurnKey()
    if (!key) {
      return
    }
    const now = Date.now()
    if (now - lastTurnPersistAt < 300) {
      return // 节流：流式期间每帧都写 localStorage 太频繁
    }
    lastTurnPersistAt = now
    try {
      localStorage.setItem(key, JSON.stringify(activeTurn))
    } catch {
      // 写不进去（隐私模式/配额）⇒ 不阻断对话
    }
  }

  /** 记下最后收到的事件 id（续订游标）。 */
  function touchTurnCursor(eventId: number, text: string): void {
    if (!activeTurn) {
      return
    }
    activeTurn.lastEventId = eventId
    activeTurn.text = text
    const key = activeTurnKey()
    if (!key) {
      return
    }
    try {
      localStorage.setItem(key, JSON.stringify(activeTurn))
    } catch {
      // 忽略
    }
  }

  /** 这一轮结束了 ⇒ 清掉记账。 */
  function forgetTurn(): void {
    activeTurn = null
    lastTurnPersistAt = 0
    const key = activeTurnKey()
    if (key) {
      try {
        localStorage.removeItem(key)
      } catch {
        // 忽略
      }
    }
  }

  // ── ★ 站 43：刚发出、还没收到第一帧时的「我在等一个回复」记账 ─────────────
  /**
   * 发出请求、但【还没收到第一帧】时的记账。
   *
   * <p>【为什么需要】会话号与 turn 记账都要等第一帧 ⇒ 模型慢时刷新页面就没有凭据。
   * 而这一条是<b>发出请求那一刻</b>就写下的 ⇒ 刷新后至少知道「我刚才在等一个回复」
   * ⇒ 可以去问后端「那一轮还在吗」。</p>
   */
  interface PendingRequest {
    startedAt: number
    text: string
  }

  function pendingRequestKey(): string | null {
    const userId = useAuthStore().user?.userId
    return userId ? 'mvp.pendingRequest.' + userId : null
  }

  function rememberPendingRequest(text: string): void {
    const key = pendingRequestKey()
    if (!key) {
      return
    }
    try {
      localStorage.setItem(key, JSON.stringify({ startedAt: Date.now(), text } satisfies PendingRequest))
    } catch {
      // 写不进去也不阻断
    }
  }

  function readPendingRequest(): PendingRequest | null {
    const key = pendingRequestKey()
    if (!key) {
      return null
    }
    try {
      const raw = localStorage.getItem(key)
      if (!raw) {
        return null
      }
      const parsed = JSON.parse(raw) as PendingRequest
      // ★ 太久的（比如 30 分钟前）就不认了 —— 那一轮早该结束了
      return parsed && Date.now() - (parsed.startedAt ?? 0) < 30 * 60 * 1000 ? parsed : null
    } catch {
      return null
    }
  }

  function forgetPendingRequest(): void {
    const key = pendingRequestKey()
    if (key) {
      try {
        localStorage.removeItem(key)
      } catch {
        // 忽略
      }
    }
  }

  /** 读回记账（刷新后用）。 */
  function readActiveTurn(): ActiveTurn | null {
    const key = activeTurnKey()
    if (!key) {
      return null
    }
    try {
      const raw = localStorage.getItem(key)
      if (!raw) {
        return null
      }
      const parsed = JSON.parse(raw) as ActiveTurn
      return parsed && parsed.turnId ? parsed : null
    } catch {
      return null
    }
  }

  // 会话号一变就落盘（新建对话 ⇒ null ⇒ 清掉）。
  // ⚠️ flush 必须同步：默认的 'pre' 要等下一个 tick 才跑，
  //    用户「改完会话立刻关标签页」就会丢 —— 持久化必须【当场】生效。
  watch(sessionId, persistCurrentSession, { flush: 'sync' })

  /**
   * ★ 站 75：新会话拿到服务端会话号时，把草稿从「新会话」搬到真实会话号下。
   *
   * <p>为什么需要搬：首条消息发出前会话号是 {@code null}（草稿存在 {@code __new__} 下），
   * 发出后服务端给了真实会话号 ⇒ 不搬的话，那份草稿就<b>永远留在「新会话」里</b>，
   * 用户切回这个会话时看到的是空框 —— 又是一个「数据看起来丢了」的现象。</p>
   */
  watch(
    sessionId,
    (now, before) => {
      if (!before && now) {
        const carried = drafts.value[NEW_DRAFT_KEY]
        if (carried) {
          drafts.value = { ...drafts.value, [now]: carried }
          setDraft(null, '')
        }
      }
    },
    { flush: 'sync' },
  )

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
   * —— 拿到的是代理，改它才会触发重渲染。</p>
   */
  async function send(text: string): Promise<void> {
    const content = text.trim()
    if (!content) {
      return
    }
    // ★ 站 40：一次只允许一个对话在进行中 —— 已在回复时直接拒绝（UI 层输入框已禁用，这里是防御）
    if (sending.value) {
      hint.value = BUSY_HINT
      return
    }
    hint.value = ''

    // ★ 本轮代数在发起那刻定死；之后任何「换窗口」的操作都会让它失效
    const myGeneration = ++generation
    const controller = new AbortController()
    inflight = controller

    const userMessageId = append('user', content, 'done').id
    const placeholder = append('assistant', '', 'pending')
    // ★ 站 43：发出请求【那一刻】就记一笔 ⇒ 模型慢、首帧还没来时刷新也有凭据
    rememberPendingRequest(content)
    // ★ 站 75：草稿随消息一起离开输入框（只清【当前会话】这一条，别的会话的草稿不动）
    setDraft(sessionId.value, '')

    try {
      // ★ 首条消息不带 sessionId（null ⇒ 后端生成），后续消息带上一轮回写的服务端 id
      for await (const event of chatStream(
        { sessionId: sessionId.value ?? undefined, message: content },
        controller.signal,
      )) {
        if (generation !== myGeneration) {
          continue // 窗口已被换掉 ⇒ 这条流属于旧窗口，整帧丢弃
        }
        if (event.type === 'delta') {
          // ★ 站 41：首帧就带回会话号 ⇒ 立刻写回（⇒ localStorage 落盘）
          //   用户在回复生成中刷新页面，也能回到【同一轮】而不是「上一个成功会话」。
          if (event.sessionId && !sessionId.value) {
            sessionId.value = event.sessionId
          }
          const target = findById(placeholder.id)
          if (target) {
            // 逐片拼接 —— 这就是打字机效果的来源
            target.content += event.text
            target.status = 'streaming'
          }
          // ★ 站 42：记下 turn 号与游标 ⇒ 刷新后能【续订】接着流
          if (event.turnId) {
            const current = findById(placeholder.id)?.content ?? ''
            const seq = Number(event.id ?? 0)
            if (!activeTurn || activeTurn.turnId !== event.turnId) {
              rememberTurn(event.turnId, sessionId.value ?? '', seq, current)
            } else {
              touchTurnCursor(seq, current)
            }
            // ★ 已经有 turn 账了 ⇒ pendingRequest 的使命完成
            forgetPendingRequest()
          }
        } else if (event.type === 'done') {
          // ★ 后端回话里带着生效的会话号（首条消息时后端生成的），以后续用它
          if (event.sessionId) {
            sessionId.value = event.sessionId
          }
          const target = findById(placeholder.id)
          if (target) {
            target.status = 'done'
            // ★ 站 14：done 帧带的是【权威终稿】—— 治理链（脱敏 + 金额接地修正）改写后的正文。
            //   delta 是逐片吐出的，模型抄错金额时来不及在流里修（站 17 实测过：
            //   工具返回 299.00，模型写成 0.00），而终稿里已经按工具真值修正 ⇒ 以终稿为准。
            //   这样「用户最终看到的 == 落库的 == 审计记录的」是同一份字符串。
            //   没拿到终稿（reply 为空）时保留已收到的内容 —— 用户已经看到了它。
            // ★ 站 44：终稿与【已经显示的流式内容】一致时【不要整块替换】
            //   —— 整块替换会让整段文字重排，视觉上像「又输出了一遍」
            //   （实测：本地模型慢 ⇒ 流式很长 ⇒ 跳变很明显）。
            //   只有终稿真的【不一样】时才替换（那是要修正数字，必须以终稿为准，站 14 的立意）。
            if (event.reply && event.reply !== target.content
                && event.reply.trim() !== target.content.trim()) {
              target.content = event.reply
            }
          }
          // ★ 站 42：这一轮结束了 ⇒ 清掉续订记账
          forgetTurn()
          forgetPendingRequest()
          // 会话行是首条消息时创建的 ⇒ 刷新侧栏列表
          void refreshSessions()
        } else if (event.type === 'error') {
          // ★ 站 42：后端拒绝（11003「有消息正在生成中」）时，
          //   把提示与【重试入口】落在【用户发出的那条消息】上
          //   （业界的同款交互：消息下方一行提示 + 旁边一个重试图标）
          //   ⇒ 用户等那一轮结束后点一下就能再发。
          const sent = findById(userMessageId)
          const rejected = event.message.includes('正在进行中') || event.message.includes('稍后再试')
          if (sent && rejected) {
            sent.retryable = true
            sent.retryHint = event.message
            // 助手占位气泡没有内容 ⇒ 删掉（留个空气泡会让用户以为还在生成）
            const empty = findById(placeholder.id)
            if (empty && !empty.content) {
              const index = messages.value.findIndex((m) => m.id === placeholder.id)
              if (index >= 0) {
                messages.value.splice(index, 1)
              }
            }
            hint.value = event.message
            forgetTurn()
            forgetPendingRequest()
          } else {
            const target = findById(placeholder.id)
            if (target) {
              target.status = 'error'
              // ⚠️ 保留已收到的内容 —— 用户已经看到半截了，清空会闪回空白
              target.content += (target.content ? '\n' : '') + `[流式错误] ${event.message}`
            }
            hint.value = '请求失败，见上方气泡'
          }
        }
      }
    } catch (e) {
      if (generation !== myGeneration) {
        return // 窗口已换掉 ⇒ 旧窗口的错误不该出现在新窗口
      }
      const target = findById(placeholder.id)
      if (target) {
        target.status = 'error'
        target.content +=
          (target.content ? '\n' : '') + `[请求失败] ${e instanceof Error ? e.message : String(e)}`
      }
      hint.value = '请求失败，见上方气泡'
    } finally {
      if (inflight === controller) {
        inflight = null
      }
    }
  }

  /**
   * ★ 阶段 B：「新建对话」—— <b>空窗口里重复点 = 原地复用</b>（DeepSeek 语义）。
   *
   * <p>三种情形：</p>
   * <ol>
   *   <li>已经在空窗口（没有消息、也没有会话号）⇒ <b>什么都不做</b>，
   *       不会产生第二个空窗口（ragent 的 {@code createSession} 就是这么写的）；</li>
   *   <li>★ <b>站 40：有在飞的流 ⇒ 拒绝并提示</b>（<b>不再 abort</b>）——
   *       旧行为是把在飞的流掐掉，界面上就留下一条<b>半截回复</b>
   *       （用户实测：连续快速新建几个对话再提问，只有最后一个完整，其余全被截断）。
   *       现在改成「一次只允许一个对话在进行中」⇒ 直接拒绝、说明原因；</li>
   *   <li>否则 ⇒ 清空消息与提示条，会话号置 null（= 进入新的空对话窗口）。</li>
   * </ol>
   */
  function newConversation(): void {
    if (messages.value.length === 0 && sessionId.value === null) {
      // ★ 幂等：已经是空窗口，原地复用
      hint.value = ''
      return
    }
    // ★ 站 42：**允许**在别的会话还在生成时另开会话（业界的同款交互）。
    //   那一轮照常在后台跑完并落库（站 41）；这一轮如果用户在这里发消息，
    //   后端会拒绝（11003）⇒ 那条消息上出现「提示 + 重试」（见 send 的 error 分支）。
    //   ⚠️ 这里【不打断】在飞的流：abort 只是断掉前端的显示，
    //   后端那一轮会继续跑完（站 41 的语义）。
    resetWindow()
  }

  /**
   * ★ 站 40：<b>强制</b>切到新的空窗口（无视「正在回复」）。
   *
   * <p>只有「删除当前会话」这种明确的破坏性操作才走它 ——
   * 会话都被删了，继续留着那个窗口只会让下一次请求打在一个不存在的会话上。</p>
   */
  function resetWindow(): void {
    generation += 1 // 作废在飞的流
    inflight?.abort()
    inflight = null
    messages.value = []
    hint.value = ''
    sessionId.value = null
  }

  /**
   * ★ 站 41：历史里【最后一条是用户消息】⇒ 那一轮还在跑。
   *
   * <p>为什么这个信号可靠：<b>assistant 消息是在轮次收尾时才落库的</b>
   * （后端 {@code persistAndAudit}）⇒ 只要最后一条还是用户消息，
   * 就说明这一轮的答复还没写进来。</p>
   */
  function looksStillRunning(list: ChatMessage[]): boolean {
    return list.length > 0 && list[list.length - 1].role === 'user'
  }

  /**
   * ★ 站 41：守着「刷新时还在跑的那一轮」，跑完自动显示完整答复。
   *
   * <p>站 41 之后，后端不再因为客户端断开而掐断这一轮 ⇒ 它会跑完并落库完整正文。
   * 用户刷新回来时可能只看到自己那条问题 ⇒ 这里定时补拉历史，
   * 直到 assistant 消息出现（最多 30 秒）。</p>
   */
  async function watchPendingReply(id: string, myGeneration: number): Promise<void> {
    for (let i = 0; i < 15; i++) {
      await new Promise((r) => setTimeout(r, 2000))
      if (generation !== myGeneration) {
        return // 窗口已换 ⇒ 别再打扰
      }
      try {
        const page = await conversationHistory(id)
        if (generation !== myGeneration) {
          return
        }
        const fresh = page.messages.map(toChatMessage)
        if (!looksStillRunning(fresh)) {
          messages.value = fresh
          hint.value = ''
          return
        }
      } catch {
        return // 拉不到就算了（提示还在）
      }
    }
    if (generation === myGeneration) {
      hint.value = PENDING_REPLY_HINT
    }
  }

  /** ★ 阶段 B：切换到某个已有会话（拉历史）。 */
  async function openConversation(id: string): Promise<void> {
    if (id === sessionId.value) {
      return
    }
    // ★ 站 42：切换会话【不打断】正在跑的流（那一轮在后台跑完并落库）。
    //   想看它跑完的样子？切回去即可（或者刷新后自动接回，见 restoreActiveTurn）。
    // ★ 本次切换的代数：拉取期间用户可能又切走 / 新建了对话
    const myGeneration = ++generation
    inflight?.abort()
    inflight = null
    messages.value = []
    hint.value = ''
    sessionId.value = id
    try {
      const page = await conversationHistory(id)
      // ⚠️ 拉取期间窗口已换 ⇒ 丢弃过期结果（否则会把 A 会话的消息显示在 B 会话里）
      if (generation !== myGeneration) {
        return
      }
      messages.value = page.messages.map(toChatMessage)
      // ★ 站 42：只有【确实有一轮在跑】（有 turn 记账且就是这个会话）才提示 + 补拉。
      //   ⚠️ 不要再靠「历史最后一条是用户消息」去猜（站 41 的做法有假阳性：
      //   上一轮失败时 assistant 消息没落库，历史里也会只剩一条 user 消息
      //   ⇒ 会被误判成「还在跑」⇒ 白白提示 30 秒）。
      //   真正的判据是【turn 记账】：那是后端告诉我们「这一轮确实在跑」的凭据。
      const pending = readActiveTurn()
      if (pending && pending.sessionId === id) {
        hint.value = PENDING_REPLY_HINT
        void watchPendingReply(id, myGeneration)
      }
    } catch (e) {
      if (generation === myGeneration) {
        hint.value = `加载会话失败：${e instanceof Error ? e.message : String(e)}`
      }
    }
  }

  /**
   * ★ 站 42：<b>刷新后接回「正在进行的同一轮」</b>（业界的标准做法）。
   *
   * <p>流程：读 localStorage 里的记账（turn 号 + 游标 + 已显示的正文）
   * → 恢复那个会话窗口 → 把已显示的正文放回气泡 → 调续订端点
   * ⇒ 服务端把这一轮<b>还没发出去的帧重放一遍</b>、再接上实时推送
   * ⇒ 用户看到的是「接着流」，而不是「重新拉历史看到最终答复」。</p>
   *
   * @returns 是否有正在进行的轮次被接回
   */
  async function restoreActiveTurn(): Promise<boolean> {
    const saved = readActiveTurn()
    if (!saved) {
      // ★ 站 43：还没有 turn 账（多半是【第一帧还没来】就刷新了）
      //   ⇒ 问后端「我这一轮还在跑吗」⇒ 在 ⇒ 从头续订（重放这一轮的全部帧）。
      const pending = readPendingRequest()
      if (!pending) {
        return false
      }
      let active: { turnId: string; sessionId: string } | null = null
      try {
        active = await fetchActiveTurn()
      } catch {
        active = null
      }
      if (!active) {
        // 后端说没有在跑的 ⇒ 那一轮已经结束（或从没跑起来）⇒ 清掉记账
        forgetPendingRequest()
        return false
      }
      // ★ 从头续订（lastEventId = 0 ⇒ 服务端重放这一轮的全部帧）
      //   ⇒ 用户看到的是「从头接着打字」（ChatGPT 的行为）
      //   ⚠️ 此时【还没显示过任何回复】⇒ 气泡初始是空的
      return await resumeTurn(active.turnId, active.sessionId, 0, '')
    }
    // 路径一：已经有 turn 账（第一帧到过了）⇒ 带着游标与已显示的正文续订
    return await resumeTurn(saved.turnId, saved.sessionId, saved.lastEventId, saved.text)
  }

  /**
   * ★ 站 42/43：<b>续订某一轮</b> —— 服务端重放 {@code lastEventId} 之后的帧 + 接上实时推送。
   *
   * @param turnId      那一轮的 turn 号
   * @param sessionId   会话号（用来把历史拉回来 ⇒ 用户那条消息不会消失）
   * @param lastEventId 已收到的最大事件 id（0 = 从头重放）
   * @param text        已经显示出来的正文（刷新前看到的部分）
   */
  async function resumeTurn(
    turnId: string,
    sid: string,
    lastEventId: number,
    text: string,
  ): Promise<boolean> {
    const myGeneration = ++generation
    // ★ 先把历史拉回来：用户那条消息早就落库了（recordUser 是同步的）⇒ 别让它消失
    let alreadyAnswered = false
    try {
      const page = await conversationHistory(sid)
      if (generation === myGeneration) {
        messages.value = page.messages.map(toChatMessage)
        // ★★ 站 44：这一轮若【已经跑完并落库】⇒ 历史里已经有它的完整答复
        //   （assistant 消息只在轮次收尾时落库 ⇒ 看到它就说明这一轮结束了）
        //   ⇒ 此时【不能再补一个续订气泡】—— 否则屏幕上会出现【两份回答】：
        //   历史里一份（完整）+ 续订重放一份 ⇒ 用户看到「流式一遍、整块又一遍」。
        //   （实测：刷新发生在那一轮跑完之后时就是这个现象。）
        const last = messages.value[messages.value.length - 1]
        alreadyAnswered = !!last && last.role === 'assistant'
      }
    } catch {
      // 拉不到就先空着（下面的气泡照样能显示）
    }
    if (generation !== myGeneration) {
      return false
    }
    if (alreadyAnswered) {
      // 已经有完整答复了 ⇒ 收工（清记账），【不要】再续订
      forgetTurn()
      forgetPendingRequest()
      return true
    }
    hint.value = ''
    sessionId.value = sid
    // 已显示的那部分放回气泡（刷新前已经看到的内容不能丢）
    const bubble = append('assistant', text, 'streaming')
    activeTurn = { turnId, sessionId: sid, lastEventId, text }

    const controller = new AbortController()
    inflight = controller
    try {
      for await (const event of resumeChatStream(turnId, lastEventId, controller.signal)) {
        if (generation !== myGeneration) {
          return false
        }
        if (event.type === 'delta') {
          const target = findById(bubble.id)
          if (target) {
            target.content += event.text
            target.status = 'streaming'
          }
          if (event.id) {
            touchTurnCursor(Number(event.id), findById(bubble.id)?.content ?? text)
          }
        } else if (event.type === 'done') {
          const target = findById(bubble.id)
          if (target) {
            target.status = 'done'
            // ★ 站 44：终稿与【已经显示的流式内容】一致时【不要整块替换】
            //   —— 整块替换会让整段文字重排，视觉上像「又输出了一遍」
            //   （实测：本地模型慢 ⇒ 流式很长 ⇒ 跳变很明显）。
            //   只有终稿真的【不一样】时才替换（那是要修正数字，必须以终稿为准，站 14 的立意）。
            if (event.reply && event.reply !== target.content
                && event.reply.trim() !== target.content.trim()) {
              target.content = event.reply
            }
          }
          forgetTurn()
          forgetPendingRequest()
          void refreshSessions()
        } else if (event.type === 'error') {
          const target = findById(bubble.id)
          if (target) {
            target.status = 'error'
            target.content += (target.content ? '\n' : '') + `[流式错误] ${event.message}`
          }
          forgetTurn()
          forgetPendingRequest()
        }
      }
    } catch (e) {
      // 续订失败 ⇒ 这一轮已经结束（或过期）⇒ 回退到「拉历史」，至少拿到最终答复
      console.warn('[chat] 续订失败，回退到拉历史：', e)
      try {
        const page = await conversationHistory(sid)
        if (generation === myGeneration) {
          messages.value = page.messages.map(toChatMessage)
        }
      } catch {
        // 拉不到就放弃（界面保持原样）
      }
      forgetTurn()
      forgetPendingRequest()
    } finally {
      if (inflight === controller) {
        inflight = null
      }
    }
    return true
  }

  /**
   * ★ 站 42：<b>重试</b>一条被拒绝的消息。
   *
   * <p>场景：另开一个会话发消息时，上一轮还在生成 ⇒ 后端拒绝（11003）
   * ⇒ 那条消息上出现「提示 + 重试」⇒ 那一轮结束后点一下即可再发。</p>
   */
  async function retry(messageId: string): Promise<void> {
    const target = findById(messageId)
    if (!target || target.role !== 'user') {
      return
    }
    const content = target.content
    // 把这条消息与它后面的气泡清掉（重试 = 重发这一轮）
    const index = messages.value.findIndex((m) => m.id === messageId)
    if (index >= 0) {
      messages.value.splice(index, messages.value.length - index)
    }
    await send(content)
  }

  /** ★ 阶段 B：刷新侧栏会话列表。 */
  async function refreshSessions(): Promise<void> {
    sessionsLoading.value = true
    try {
      sessions.value = await listConversations()
    } catch {
      // 列表拉不到不影响当前对话 —— 侧栏显示空即可
      sessions.value = []
    } finally {
      sessionsLoading.value = false
    }
  }

  /** ★ 阶段 B：关闭会话（后端软删），并把它从侧栏移除。 */
  async function removeConversation(id: string): Promise<void> {
    await deleteConversation(id)
    if (sessionId.value === id) {
      // ★ 站 40：删除当前会话属于明确的破坏性操作 ⇒ 强制切窗口（不等回复结束）
      resetWindow()
    }
    await refreshSessions()
  }

  /**
   * 清空一切（登出 / 401 时用）—— <b>包括会话列表</b>。
   *
   * <p>与 {@link newConversation} 的区别：那个只换窗口，列表保留；这个是「换人」，
   * 别人的会话列表绝不能留在界面上。</p>
   */
  function reset(): void {
    generation += 1
    inflight?.abort()
    inflight = null
    messages.value = []
    hint.value = ''
    sessionId.value = null
    sessions.value = []
    // ★ 站 42：换人登录 ⇒ 上一人的 turn 记账不能留着
    forgetTurn()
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
    sessions,
    sessionsLoading,
    sending,
    send,
    newConversation,
    openConversation,
    refreshSessions,
    removeConversation,
    reset,
    // ★ 阶段 B8：刷新后恢复当前会话
    savedSessionId,
    // ★ 站 42：刷新后接回正在进行的同一轮 / 重试被拒绝的消息
    restoreActiveTurn,
    retry,
    // ★ 站 75：输入框草稿（按会话分）
    draftFor,
    setDraft,
    // 导出给测试用：状态机是纯逻辑，测它比测整条链路精确得多
    findById,
  }
})

/** 后端历史消息 → 前端内部模型（历史消息一律是「已完成」态）。 */
function toChatMessage(m: HistoryMessage): ChatMessage {
  return {
    id: `hist-${m.id}`,
    role: m.role.toLowerCase() === 'assistant' ? 'assistant' : 'user',
    content: m.content,
    status: 'done',
    createdAt: m.createdAtMs ?? Date.now(),
  }
}
