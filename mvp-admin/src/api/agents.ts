import { del, get, post, put } from './http'
import type { PromptSlotRow } from './promptSlots'

/**
 * ★ 站 112（批次 B）：<b>智能体</b>的管理 API。
 *
 * <p>★ 智能体 = 一套独立的人设（提示词槽位）+ 一个「是否被新会话采用」的开关。</p>
 */

/** 一个智能体。 */
export interface AgentRow {
  id: string
  name: string
  description?: string
  /** 槽位前缀（空 = 默认智能体）。 */
  promptPrefix: string
  /** 是否被新会话采用。 */
  active: boolean
  createdBy?: string
  createTime?: string
  updateTime?: string
}

/** 智能体列表。 */
export function fetchAgents(): Promise<{
  rows: AgentRow[]
  activeId?: string
  口径?: string
}> {
  return get<{ rows: AgentRow[]; activeId?: string; 口径?: string }>('/api/admin/agents')
}

/** 新建智能体。 */
export function createAgent(payload: {
  name: string
  description?: string
  promptPrefix?: string
}): Promise<{ id: string; name: string; promptPrefix: string; active: boolean }> {
  return post('/api/admin/agents', payload)
}

/** 改名称与描述（★ 前缀不可改）。 */
export function updateAgent(
  id: string,
  payload: { name: string; description?: string },
): Promise<{ id: string; name: string; description?: string }> {
  return put(`/api/admin/agents/${encodeURIComponent(id)}`, payload)
}

/** 删一个（★ 激活中的不能删）。 */
export function deleteAgent(id: string): Promise<unknown> {
  return del(`/api/admin/agents/${encodeURIComponent(id)}`)
}

/** 激活一个（★ 其余自动置 0；新会话立即生效）。 */
export function activateAgent(id: string): Promise<{ id: string; active: boolean; 口径?: string }> {
  return post(`/api/admin/agents/${encodeURIComponent(id)}/activate`, {})
}

/** 某个智能体的槽位。 */
export function fetchAgentPrompts(id: string): Promise<{
  rows: PromptSlotRow[]
  agentId?: string
  agentName?: string
  promptPrefix?: string
  口径?: string
}> {
  return get(`/api/admin/agents/${encodeURIComponent(id)}/prompts`)
}

/** 保存某个智能体的槽位。 */
export function saveAgentPrompt(id: string, slotKey: string, content: string): Promise<unknown> {
  return put(
    `/api/admin/agents/${encodeURIComponent(id)}/prompts/${encodeURIComponent(slotKey)}`,
    { content },
  )
}

/** 恢复某个智能体的槽位默认值。 */
export function resetAgentPrompt(id: string, slotKey: string): Promise<unknown> {
  return post(
    `/api/admin/agents/${encodeURIComponent(id)}/prompts/${encodeURIComponent(slotKey)}/reset`,
    {},
  )
}
