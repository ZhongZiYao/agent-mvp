import { del, get, post } from './http'

/**
 * ★ 站 106：<b>意图规则</b>的管理 API。
 *
 * <p>★ 规则表已可维护，但尚未接进意图判定链路 ⇒ 改它<b>不会立刻改变对话行为</b>。</p>
 */

/** 一条意图规则。 */
export interface IntentRuleRow {
  intent: string
  /** 逗号分隔的关键词。 */
  keywords?: string
  category?: string
  enabled: number
  updatedBy?: string
  updateTime?: string
}

/** 全部规则。 */
export function fetchIntentRules(): Promise<{ rows: IntentRuleRow[]; 口径?: string }> {
  return get<{ rows: IntentRuleRow[]; 口径?: string }>('/api/admin/intent-rules')
}

/** 新建或更新一条规则。 */
export function saveIntentRule(payload: {
  intent: string
  keywords?: string
  category?: string
  enabled: boolean
}): Promise<unknown> {
  return post('/api/admin/intent-rules', payload)
}

/** 删除一条规则。 */
export function deleteIntentRule(intent: string): Promise<unknown> {
  return del(`/api/admin/intent-rules/${encodeURIComponent(intent)}`)
}
