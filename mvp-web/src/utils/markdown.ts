/**
 * 站 17：<b>极简 Markdown 解析</b>（零依赖、XSS 安全）。
 *
 * <h3>为什么自己写而不是引 marked / markdown-it</h3>
 * <ul>
 *   <li><b>离线纪律</b>：本项目的依赖变更要走「先联网拉一次」的路子，
 *       而前端产物只是个 demo，不值得为它加一个运行时依赖；</li>
 *   <li><b>XSS</b>：本文件产出的是<b>结构化数据</b>（不是 HTML 字符串），
 *       由 Vue 模板渲染 ⇒ <b>全程不用 v-html</b>，模型输出的内容无法注入脚本。
 *       这一点比「引一个成熟库」更重要 —— 成熟库也常被误用成 v-html 注入。</li>
 * </ul>
 *
 * <h3>支持范围（够用即可）</h3>
 * 段落、标题、<b>无序/有序列表</b>、GFM 表格、围栏代码块，
 * 行内的 <b>加粗</b> / *斜体* / `行内代码`。
 *
 * <h3>为什么要自己解析：调研结论</h3>
 * <p>「<b>只允许你的界面能渲染得好的 markdown</b>」是社区共识
 * （CommonMark <b>不含表格</b>，表格是 GFM 扩展）——
 * 所以提示词里同时要求「多项每行一条、不要 Markdown 表格」，
 * 而渲染器这边仍然把表格支持上：模型偶尔还是会写表格，
 * 渲染器得能兜住。</p>
 */

/** 行内片段。 */
export interface InlineRun {
  text: string
  bold?: boolean
  italic?: boolean
  code?: boolean
}

/** 块级结构。 */
export type MarkdownBlock =
  | { type: 'paragraph'; runs: InlineRun[] }
  | { type: 'heading'; level: number; runs: InlineRun[] }
  | { type: 'bullet'; items: InlineRun[][] }
  | { type: 'ordered'; items: InlineRun[][] }
  | { type: 'code'; text: string }
  | { type: 'table'; head: InlineRun[][]; rows: InlineRun[][][] }

/**
 * 解析 Markdown → 块序列。
 *
 * <p><b>段落里保留换行</b>（而不是 CommonMark 的「软换行=空格」）：
 * 模型经常用换行分隔「结论」与「补充说明」，
 * 折成一行会让这两段挤在一起。</p>
 */
export function parseMarkdown(text: string): MarkdownBlock[] {
  if (!text) {
    return []
  }
  const lines = text.replace(/\r\n/g, '\n').split('\n')
  const blocks: MarkdownBlock[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]

    // 空行 → 跳过
    if (line.trim() === '') {
      i++
      continue
    }

    // 围栏代码块
    const fence = line.trim().match(/^```(.*)$/)
    if (fence) {
      const body: string[] = []
      i++
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        body.push(lines[i])
        i++
      }
      if (i < lines.length) {
        i++ // 吃掉收尾的 ```
      }
      blocks.push({ type: 'code', text: body.join('\n') })
      continue
    }

    // 标题
    const heading = line.match(/^(#{1,6})\s+(.*)$/)
    if (heading) {
      blocks.push({
        type: 'heading',
        level: heading[1].length,
        runs: parseInline(heading[2].trim()),
      })
      i++
      continue
    }

    // GFM 表格：当前行含 |，且下一行是分隔行
    if (line.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const head = splitTableRow(line)
      i += 2
      const rows: InlineRun[][][] = []
      while (i < lines.length && lines[i].includes('|') && lines[i].trim() !== '') {
        rows.push(splitTableRow(lines[i]).map(parseInline))
        i++
      }
      blocks.push({ type: 'table', head: head.map(parseInline), rows })
      continue
    }

    // 无序列表
    if (/^\s*[-*+]\s+/.test(line)) {
      const items: InlineRun[][] = []
      while (i < lines.length && /^\s*[-*+]\s+/.test(lines[i])) {
        items.push(parseInline(lines[i].replace(/^\s*[-*+]\s+/, '')))
        i++
      }
      blocks.push({ type: 'bullet', items })
      continue
    }

    // 有序列表
    if (/^\s*\d+[.)]\s+/.test(line)) {
      const items: InlineRun[][] = []
      while (i < lines.length && /^\s*\d+[.)]\s+/.test(lines[i])) {
        items.push(parseInline(lines[i].replace(/^\s*\d+[.)]\s+/, '')))
        i++
      }
      blocks.push({ type: 'ordered', items })
      continue
    }

    // 段落：连续的非空行合并（保留换行）
    const paragraph: string[] = []
    while (
      i < lines.length &&
      lines[i].trim() !== '' &&
      !/^\s*[-*+]\s+/.test(lines[i]) &&
      !/^\s*\d+[.)]\s+/.test(lines[i]) &&
      !/^#{1,6}\s+/.test(lines[i]) &&
      !lines[i].trim().startsWith('```')
    ) {
      paragraph.push(lines[i])
      i++
    }
    if (paragraph.length) {
      blocks.push({ type: 'paragraph', runs: parseInline(paragraph.join('\n')) })
    }
  }

  return blocks
}

/** 表格分隔行判定：每格都是 `:---` / `---` / `:---:` 形态。 */
function isTableSeparator(line: string): boolean {
  if (!line.includes('-') || !line.includes('|')) {
    return false
  }
  const cells = splitTableRow(line)
  return cells.length > 0 && cells.every((c) => /^:?-{1,}:?$/.test(c.trim()))
}

/** 拆表格行：去掉首尾竖线，按 | 切分。 */
function splitTableRow(line: string): string[] {
  return line
    .trim()
    .replace(/^\|/, '')
    .replace(/\|$/, '')
    .split('|')
    .map((c) => c.trim())
}

/**
 * 行内解析：**加粗** / *斜体* / `代码`。
 *
 * <p><b>顺序</b>：先认 `代码`（代码里的星号不该被当强调）、再认加粗、最后斜体。
 * 认不出来的字符一律当普通文本 —— <b>不做任何 HTML 转义</b>，
 * 因为渲染端根本不走 v-html。</p>
 */
export function parseInline(text: string): InlineRun[] {
  const runs: InlineRun[] = []
  let buffer = ''
  let i = 0

  const flush = () => {
    if (buffer) {
      runs.push({ text: buffer })
      buffer = ''
    }
  }

  while (i < text.length) {
    const ch = text[i]

    if (ch === '`') {
      const end = text.indexOf('`', i + 1)
      if (end > i) {
        flush()
        runs.push({ text: text.slice(i + 1, end), code: true })
        i = end + 1
        continue
      }
    }

    if (ch === '*') {
      const bold = text[i + 1] === '*'
      const marker = bold ? '**' : '*'
      const end = text.indexOf(marker, i + marker.length)
      if (end > i) {
        const inner = text.slice(i + marker.length, end)
        if (inner) {
          flush()
          runs.push({ text: inner, bold: bold || undefined, italic: bold ? undefined : true })
          i = end + marker.length
          continue
        }
      }
    }

    buffer += ch
    i++
  }

  flush()
  return runs
}

/** 纯文本里的行数（用于「要不要渲染成 Markdown」的判断与测试）。 */
export function countBlocks(text: string): number {
  return parseMarkdown(text).length
}
