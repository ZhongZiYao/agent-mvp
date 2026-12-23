import { get, post, put } from './http'

/**
 * ★ 站 104：<b>提示词槽位</b>的管理 API。
 *
 * <p>★ 改提示词不用发版：管理台改完，<b>新建会话立即生效</b>。</p>
 */

/** 一个槽位。 */
export interface PromptSlotRow {
  slotKey: string
  label: string
  /** 代码里的内置值（★ 恢复默认的基准）。 */
  builtin: string
  /** 当前生效的值（有覆盖用覆盖、没有用内置）。 */
  content: string
  /** 是否被改过。 */
  overridden: boolean
  updatedBy?: string
  updateTime?: string
}

/** 全部槽位。 */
export function fetchPromptSlots(): Promise<{ rows: PromptSlotRow[]; 口径?: string }> {
  return get<{ rows: PromptSlotRow[]; 口径?: string }>('/api/admin/prompts')
}

/** 保存覆盖（★ 空内容 = 回到内置值）。 */
export function savePromptSlot(slotKey: string, content: string): Promise<unknown> {
  return put(`/api/admin/prompts/${encodeURIComponent(slotKey)}`, { content })
}

/** 恢复默认。 */
export function resetPromptSlot(slotKey: string): Promise<unknown> {
  return post(`/api/admin/prompts/${encodeURIComponent(slotKey)}/reset`, {})
}
