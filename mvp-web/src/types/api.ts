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

/** 同步聊天响应 —— 对应后端 {@code ChatController.ChatReply}。 */
export interface ChatReply {
  sessionId: string
  reply: string
}

// ────────────────────────────── 前端内部模型 ──────────────────────────────

/** 消息角色。 */
export type MessageRole = 'user' | 'assistant'

/**
 * 一条消息的生命周期状态。
 *
 * <p>只有三种：发出去了（{@code pending}）、拿到答复（{@code done}）、失败（{@code error}）。
 * 改造前还有 {@code streaming}，那是流式通道才需要的。
 */
export type MessageStatus = 'pending' | 'done' | 'error'

/** 前端内部的一条消息。 */
export interface ChatMessage {
  /** 稳定 id（前端生成，{@code v-for} 的 {@code :key} 用）。 */
  id: string
  role: MessageRole
  content: string
  status: MessageStatus
  /** 创建时间戳。 */
  createdAt: number
}
