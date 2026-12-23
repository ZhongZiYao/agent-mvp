/**
 * ★ 站 100：<b>审计差异</b>的解析（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <h3>★ 为什么值得单独解析</h3>
 * <p>「谁把退款话术从 7 天改成 15 天」这种问题，
 * 只有<b>逐字段的 before/after</b>能回答 ⇒ 一句摘要不够。</p>
 *
 * <p>★ 解析失败必须<b>降级成空</b>而不是抛异常：审计详情页是「锦上添花」，
 * 解析不了不该让整页白屏。</p>
 */

/** 一条字段级差异。 */
export interface DiffRow {
  /** 字段路径（JSON Pointer 风格，如 {@code /content}）。 */
  field: string
  /** 变更前的值（可能是 null）。 */
  before: unknown
  /** 变更后的值（可能是 null）。 */
  after: unknown
}

/** 解析后端给的差异 JSON 文本。 */
export function parseDiff(jsonText: string | null | undefined): DiffRow[] {
  if (!jsonText) {
    return []
  }
  try {
    const parsed = JSON.parse(jsonText)
    if (!Array.isArray(parsed)) {
      return []
    }
    return parsed
      .filter((item) => item && typeof item === 'object' && 'field' in item)
      .map((item) => ({
        field: String((item as Record<string, unknown>).field),
        before: (item as Record<string, unknown>).before,
        after: (item as Record<string, unknown>).after,
      }))
  } catch {
    // ★ 解析不了就降级成空（详情页少一段，不影响审计列表）
    return []
  }
}

/** 字段路径 ⇒ 人话（去掉开头的斜杠，末段用中点连接）。 */
export function fieldLabel(field: string): string {
  const parts = field.split('/').filter(Boolean)
  return parts.length ? parts.join(' · ') : field
}

/** 差异里的值 ⇒ 可读文本（对象/数组压成 JSON，null 显示占位）。 */
export function valueText(value: unknown): string {
  if (value === null || value === undefined) {
    return '（空）'
  }
  if (typeof value === 'string') {
    return value
  }
  try {
    return JSON.stringify(value)
  } catch {
    return String(value)
  }
}
