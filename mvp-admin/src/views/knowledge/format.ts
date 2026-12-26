/**
 * ★ 站 100：块纠错台的口径与格式化（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <p>★ 为什么单独抽：这些是「页面上怎么读这个数」的部分，
 * 最容易出错而且出错时<b>页面不会报错</b>（只是显示得不对）。</p>
 */

/** 操作类型 ⇒ 中文。 */
export function operationLabel(operation: string | null | undefined): string {
  switch ((operation || '').toUpperCase()) {
    case 'CREATE':
      return '新增'
    case 'UPDATE':
      return '修改'
    case 'DELETE':
      return '删除'
    case 'ENABLE':
      return '启用'
    case 'DISABLE':
      return '停用'
    default:
      return operation || '未知'
  }
}

/** ISO 时间 ⇒ 「MM-DD HH:mm」（运维看的是相对时间点，不是完整纪年）。 */
export function fmtTime(iso: string | null | undefined): string {
  if (!iso) {
    return '—'
  }
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  const pad = (value: number): string => String(value).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/**
 * 摘要：正文压成一行（≤ max 字），超长补省略号。
 *
 * <p>★ 摘要只用于列表里的一眼识别，<b>不能替代正文</b>
 * ⇒ 编辑时仍然拿全文。</p>
 */
export function summarize(content: string | null | undefined, max = 60): string {
  const text = (content || '').replace(/\s+/g, ' ').trim()
  if (text.length <= max) {
    return text
  }
  return `${text.slice(0, max)}…`
}

/**
 * 停用的块不进召回 ⇒ 这条口径要在界面上写出来（否则运营会以为「还在生效」）。
 */
export function enabledHint(enabled: number): string {
  return enabled === 1 ? '停用后这一块不再进入召回结果。' : '这一块当前不进入召回结果。'
}
