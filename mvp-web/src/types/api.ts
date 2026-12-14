/**
 * 前后端契约的类型落点。
 *
 * <p><b>这份文件就是「协议」本身</b>。后端 {@code ChatController} 用 record，
 * 这里是 TS interface —— 两边没有任何编译期关联：
 * 字段名拼错了两边都绿，跑起来才发现。
 *
 * <p><b>本 demo 刻意只留同步一条路</b>，因此这里没有 WS 帧、没有受理号、没有幂等状态。
 * 改造前那份文件有 7 种 WS 帧类型 + 3 种受理状态 + 一整套幂等标记，
 * 全是「接入层工程」，与「Agent 心智模型」无关。
 */

/** 同步聊天请求 —— 对应后端 {@code ChatController.ChatRequest}。 */
export interface ChatRequest {
  /** 会话号；留空则后端新建一个。 */
  sessionId?: string
  /** 用户消息正文。 */
  message: string
}

/**
 * 同步聊天响应 —— 对应后端 {@code ChatController.ChatReply}。
 *
 * <p>⚠️ <b>站 7 之后，同步端点的响应被统一包装成 {@link Result}</b>
 * （后端 {@code ChatController} 返回 {@code Result<ChatReply>}）。
 * <b>本前端只用流式端点</b>（SSE 帧不走 {@code Result} 包装），
 * 所以这个类型目前只在同步路径上用；保留它是为了类型完整，不是为了现在就调用。
 */
export interface ChatReply {
  sessionId: string
  reply: string
}

/**
 * 统一响应体 —— 对应后端 {@code com.example.mvp.common.Result}。
 *
 * <p><b>⚠️ 与后端的字段名必须一致</b>：两边没有任何编译期关联，
 * 拼错了前端照样绿、跑起来才发现。这是「前后端契约」在 TypeScript 侧的落点。
 */
export interface Result<T> {
  /** 0 表示成功，非 0 是业务错误码。 */
  code: number
  /** 给人看的提示 —— 不用于程序判断。 */
  message: string
  /** 业务数据；失败时为 null。 */
  data: T | null
}

// ────────────────────────────── SSE 契约（站 6）──────────────────────────────

/**
 * 流式事件 —— 对应后端 {@code ChatStreamController} 的三种帧。
 *
 * <p><b>与后端的一一对应关系</b>（改任何一边，另一边要同步改）：
 * <pre>
 * 后端 ServerSentEvent.event()   前端 type
 * ────────────────────────────   ──────────
 * "delta"                          "delta"
 * "done"                           "done"
 * "error"                          "error"
 * </pre>
 *
 * <p>⚠️ <b>两边没有编译期关联</b> —— 后端是 Java record，这里是 TS interface。
 * 字段名拼错了两边都绿，跑起来才发现。
 * 后端那边有 {@code ChatStreamControllerTest} 钉住帧契约，
 * 这边有 {@code sse.test.ts} 钉住解析 —— 两边都要有，缺一边就等于没钉。
 */

/** delta 帧的负载。 */
export interface StreamDelta {
  text: string
  /**
   * ★ 站 41：生效的会话号（<b>第一帧就带</b>）。
   *
   * <p>会话号是服务端在第一条消息时生成的；原先只在 done 帧回传 ⇒
   * 用户在回复生成中刷新页面，前端就永远拿不到它 ⇒ 刷新回来恢复的是
   * 「上一个成功会话」，刚才那一轮根本找不到。
   * ⇒ 第一帧就带 ⇒ 前端立刻落盘 ⇒ 刷新后能回到同一轮。</p>
   */
  sessionId?: string
  /**
   * ★ 站 42：这一轮的 turn 号（续订的钥匙 —— 刷新后凭它 + 事件 id 接回同一轮）。
   */
  turnId?: string
}

/** done 帧的负载。 */
export interface StreamDone {
  sessionId: string
  reply: string
}

/** error 帧的负载。 */
export interface StreamError {
  message: string
}

/** 解析后的流式事件（前端内部模型）。 */
export type ChatStreamEvent =
  | { type: 'delta'; text: string; sessionId?: string; id?: string; turnId?: string }
  | { type: 'done'; sessionId: string; reply: string; id?: string }
  | { type: 'error'; message: string; id?: string }

// ────────────────────────────── 前端内部模型 ──────────────────────────────

/** 消息角色。 */
export type MessageRole = 'user' | 'assistant'

/**
 * 一条消息的生命周期状态。
 *
 * <p>同步路径只有三种：发出去了（{@code pending}）、拿到答复（{@code done}）、失败（{@code error}）。
 * <b>站 6 加了 {@code streaming}</b> —— 流式打字过程中的中间态。
 *
 * <p>⚠️ <b>它不是可选的</b>：如果 {@code sending} 只认 pending，
 * 流式打字期间输入框会提前解锁，用户能并发发两条 ⇒ 两条流交叉污染同一个气泡。
 */
export type MessageStatus = 'pending' | 'streaming' | 'done' | 'error'

/** 前端内部的一条消息。 */
export interface ChatMessage {
  /** 稳定 id（前端生成，{@code v-for} 的 {@code :key} 用）。 */
  id: string
  role: MessageRole
  content: string
  status: MessageStatus
  /** 创建时间戳。 */
  createdAt: number
  /**
   * ★ 站 42：这条消息<b>可以重试</b>（旁边显示重试按钮）。
   *
   * <p>场景：用户在一个会话还在生成时，另开一个会话发了消息 ⇒ 后端拒绝
   * （11003「有消息正在生成中」）⇒ 这条消息没被处理 ⇒ 给一个重试入口，
   * 等那一轮结束之后点一下就能再发（业界的常规做法）。</p>
   */
  retryable?: boolean
  /** ★ 站 42：重试时展示给用户的那句话（如「有消息正在生成中，请稍后再试」）。 */
  retryHint?: string
}
