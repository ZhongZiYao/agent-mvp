import { get, request } from './http'

/**
 * ★ 站 32 阶段三：长期记忆（用户可见可删）。
 *
 * <p><b>为什么用户要能看到并删除自己的记忆</b>：长期记忆是从用户自己的话里抽出来的，
 * 会长期影响他之后的每一次对话 ⇒ 「用户看不到、也删不掉」就是「系统偷偷记着用户说过的话」
 * ⇒ 那不是产品该有的形状。</p>
 */

/** 一条长期记忆。 */
export interface MemoryItem {
  /** 记忆 id。 */
  id: string
  /** 记忆正文。 */
  content: string
  /** 分类：IDENTITY（身份）/ PREFERENCE（偏好）/ CONSTRAINT（约束）。 */
  category: string
  /** 分类中文名。 */
  categoryLabel: string
  /** 来源类型：BACKGROUND（后台抽取）/ FLUSH（模型主动落盘）。 */
  sourceType: string
  /** 来源消息号（可追溯到「这句话是从哪条消息学来的」）。 */
  sourceMessageId: string | null
  /** 这条事实在对话里被表达的时间。 */
  expressedAt: string | null
  /** 写入时间。 */
  createdAt: string | null
}

/**
 * 列出当前用户的长期记忆。
 *
 * <p>⚠️ 接口<b>不接受 userId</b> —— 身份取自 JWT ⇒ 天然只能看到自己的。</p>
 */
export function listMemories(): Promise<MemoryItem[]> {
  return get<MemoryItem[]>('/api/memories')
}

/**
 * 删除一条自己的记忆。
 *
 * <p>⚠️ 走统一 HTTP 层 ⇒ 401 会被集中处理（清 token + 跳登录页）。</p>
 */
export function deleteMemory(id: string): Promise<void> {
  return request<void>(`/api/memories/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

/**
 * ★ 站 32 阶段四：清空【全部】记忆。
 *
 * <p>逐条删做不到「把我记的关于我的东西全删了」—— 用户根本说不出自己被记了哪几条。</p>
 */
export function clearAllMemories(): Promise<number> {
  return request<number>('/api/memories', { method: 'DELETE' })
}

/** 记忆开关的视图。 */
export interface MemoryConsent {
  /** 是否允许系统记住关于用户的事。 */
  enabled: boolean
  /** 最后一次改开关的时间。 */
  updatedAt: string | null
}

/** 读记忆开关（默认允许）。 */
export function getMemoryConsent(): Promise<MemoryConsent> {
  return get<MemoryConsent>('/api/memories/consent')
}

/**
 * 开关记忆。
 *
 * <p>⚠️ 关 = <b>停止写入与注入</b>，但<b>不清空</b>已有数据（用户可以再打开）；
 * 擦除走 {@link clearAllMemories}。</p>
 */
export function setMemoryConsent(enabled: boolean): Promise<MemoryConsent> {
  return request<MemoryConsent>('/api/memories/consent', {
    method: 'PUT',
    body: JSON.stringify({ enabled }),
  })
}
