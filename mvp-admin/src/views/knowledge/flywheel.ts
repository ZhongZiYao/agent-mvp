/**
 * ★ 站 103：<b>飞轮指标</b>的摊平与标签（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <p>★ 后端返回的是嵌套结构（{@code candidates: {...}} / {@code gaps: {...}}），
 * 而页面要的是「一行一个指标」⇒ 摊平规则必须<b>只有一处</b>。</p>
 */

/** 一个指标格。 */
export interface MetricCell {
  /** 分组（candidates / gaps …）。 */
  group: string
  /** 指标键（后端字段名）。 */
  key: string
  /** 中文标签。 */
  label: string
  /** 显示值（数字/比率已格式化）。 */
  value: string
  /** 口径说明（后端给的）。 */
  note?: string
}

/** 指标键 ⇒ 中文标签（★ 后端加字段时这里要跟着加 ⇒ 漏了会显示原字段名）。 */
const LABELS: Record<string, string> = {
  total: '总数',
  pending: '待处理',
  approved: '已通过',
  rejected: '已驳回',
  published: '已发布',
  reviewed: '已复评',
  publishRate: '发布率',
  open: '未处理',
  candidated: '已派生候选',
  dismissed: '已忽略',
  candidatedPublished: '候选已发布',
  toCandidateRate: '缺口→候选转化率',
}

/** 比率型字段（显示成百分比）。 */
const RATIOS = new Set(['publishRate', 'toCandidateRate'])

/** 把嵌套指标摊平成「一行一个」。 */
export function flattenMetrics(raw: unknown): MetricCell[] {
  if (!raw || typeof raw !== 'object') {
    return []
  }
  const out: MetricCell[] = []
  const root = raw as Record<string, unknown>
  for (const [group, value] of Object.entries(root)) {
    if (!value || typeof value !== 'object') {
      continue
    }
    for (const [key, raw2] of Object.entries(value as Record<string, unknown>)) {
      if (key === '口径') {
        continue
      }
      const cell: MetricCell = {
        group,
        key,
        label: LABELS[key] ?? key,
        value: formatValue(key, raw2),
      }
      const note = (value as Record<string, unknown>)['口径']
      if (typeof note === 'string') {
        cell.note = note
      }
      out.push(cell)
    }
  }
  return out
}

/** 数值 ⇒ 显示文本（★ 比率显示成百分比）。 */
export function formatValue(key: string, value: unknown): string {
  if (value === null || value === undefined) {
    return '—'
  }
  if (typeof value === 'number') {
    if (RATIOS.has(key)) {
      return `${(value * 100).toFixed(1)}%`
    }
    return String(value)
  }
  return String(value)
}
