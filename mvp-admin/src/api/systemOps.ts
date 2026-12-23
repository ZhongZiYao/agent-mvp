import { get } from './http'

/**
 * ★ 站 105：<b>系统总览</b>（只读 + 脱敏）与<b>摄取档位 schema</b>。
 */

/** 系统总览。 */
export interface SystemOverview {
  runtime: Record<string, unknown>
  model: Record<string, unknown>
  rag: Record<string, unknown>
  tools: {
    groups: { group: string; label: string; defaultActive: boolean }[]
    defaultActive: string[]
    口径?: string
  }
  口径?: string
}

/** 字段级取值（★ 后端返回的值可能是 string / number / boolean）。 */
export interface OverviewField {
  key: string
  label: string
  value: string
  /** ★ 是否敏感（后端已脱敏，这里只做视觉区分）。 */
  secret?: boolean
}

/** 摄取档位表单 schema（★ 后端下发，前端不硬编码）。 */
export interface IngestionSchema {
  parseProfileLabel: string
  options: { value: string; label: string; hint?: string }[]
  budgetFields: {
    key: string
    label: string
    defaultValue: number
    min: number
    max: number
  }[]
  口径?: string
}

/** 系统总览。 */
export function fetchSystemOverview(): Promise<SystemOverview> {
  return get<SystemOverview>('/api/admin/system/overview')
}

/** 摄取档位与切块预算的表单 schema。 */
export function fetchIngestionSchema(): Promise<IngestionSchema> {
  return get<IngestionSchema>('/api/knowledge/ingestion/schema')
}

/** 把总览对象摊成「标签 ⇒ 值」列表（★ 顺序按对象键序 ⇒ 稳定）。 */
export function toFields(raw: Record<string, unknown> | undefined): OverviewField[] {
  if (!raw) {
    return []
  }
  return Object.entries(raw).map(([key, value]) => ({
    key,
    label: key,
    value: value === null || value === undefined ? '—' : String(value),
    secret: key.toLowerCase().includes('key') || key.toLowerCase().includes('secret'),
  }))
}
