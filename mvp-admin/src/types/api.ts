/**
 * 前后端契约的类型落点 —— <b>这份文件就是「协议」本身</b>。
 *
 * <p>后端用 record（{@code KnowledgeDocumentVO} 等），这里是 TS interface ——
 * <b>两边没有任何编译期关联</b>：字段名拼错了两边都绿，跑起来才发现。
 * 所以字段名必须与后端逐字对齐。</p>
 */

/**
 * 统一响应体 —— 对应后端 {@code com.example.mvp.common.Result}。
 *
 * <p>⚠️ 与后端的字段名必须一致：{@code code} 为 0 表示成功，非 0 是业务错误码
 * （10001 参数非法 / 10002 未登录 / 10004 系统繁忙 / 10005 需要管理员）。</p>
 */
export interface Result<T> {
  /** 0 表示成功，非 0 是业务错误码。 */
  code: number
  /** 给人看的提示 —— 不用于程序判断。 */
  message: string
  /** 业务数据；失败时为 null。 */
  data: T | null
}

// ────────────────────────────── 鉴权契约 ──────────────────────────────

/** 登录响应 —— 对应后端 {@code AuthController.AuthReply}。 */
export interface AuthReply {
  userId: string
  username: string
  nickname?: string
  token: string
  expireSeconds: number
  /** 角色：USER / ADMIN。 */
  role: string
}

/** 当前用户 —— 对应后端 {@code AuthController.MeReply}。 */
export interface MeReply {
  userId: string
  username: string
  /** 角色：USER / ADMIN。★ 后端每次从库里读 ⇒ 提权后刷新即可生效。 */
  role: string
}

// ────────────────────────────── 知识库契约 ──────────────────────────────

/** 文档状态。 */
export type KnowledgeStatus = 'PENDING' | 'READY' | 'FAILED'

/**
 * 知识文档视图 —— 对应后端 {@code KnowledgeDocumentVO}。
 *
 * <p>⚠️ 字段名逐字对齐后端 record：
 * {@code docId / docName / mimeType / fileSize / status / blockCount /
 * chunkCount / lastError / createdBy / createTime}。</p>
 */
export interface KnowledgeDocumentVO {
  docId: string
  docName: string
  mimeType: string
  fileSize: number
  status: KnowledgeStatus
  blockCount: number
  chunkCount: number
  /** 最后一次失败原因（成功时为 null）。 */
  lastError: string | null
  createdBy: string
  /** 上传时间 —— 后端是 {@code LocalDateTime}，序列化成 ISO 字符串。 */
  createTime: string
  /** ★ 站 102：文档级启停（1 = 启用 / 0 = 停用）。 */
  enabled?: number
}

/**
 * 删除文档的结果 —— 对应后端 {@code DELETE /documents/{docId}}。
 *
 * ★ 站 35：「DB 删了」与「原文件删了」是<b>两笔账</b>。
 * 对象存储不可用时，文档行/块行/向量行已清干净，但原文件还留在桶里
 * ⇒ {@link objectCleaned} 为 false、{@link warning} 写明要手工清哪个对象。
 */
export interface KnowledgeDeleteOutcome {
  docId: string
  /** 原文件是否已清理（false = 对象还在桶里，需运维手工清理）。 */
  objectCleaned: boolean
  /** 没清理干净时的说明（可含对象 URL）。 */
  warning: string | null
}

/**
 * 文档切出的【块】 —— 对应后端 {@code GET /documents/{docId}/chunks}。
 *
 * <p>★ 站 30：这里不再是「规则行」（按空行猜出来的），而是**按文档结构切出来的块**
 * （标题/段落/列表/表格各自成块），所以多了一个章节路径。</p>
 */
export interface KnowledgeChunk {
  docId: string
  /** 块序号（同一文档内从 0 递增）。 */
  chunkIndex: number
  title: string
  content: string
  category: string
  source: string
  /** 章节层级路径（如 "售后政策 / 退款规则"），没有标题层级时为空。 */
  outlinePath: string
}

/** 预览原文 —— 对应后端 {@code GET /documents/{docId}/preview}。 */
/**
 * 预览结果（★ 站 31）。
 *
 * <p>★ 原来只有 `content`，而后端把 PDF/PPTX 的**原始二进制**按 UTF-8 解成字符串返回
 * （实测 47 万 / 372 万字符的乱码）⇒ 现在按 MIME 分流：</p>
 * - `mode: 'text'` —— 文本类文档，给的是**原文**；
 * - `mode: 'parsed'` —— 富文档，给的是**解析后的文本**（原始二进制浏览器看不下去）。
 *
 * <p>`note` 说明这次给的是哪一种、是否被截断。</p>
 */
export interface KnowledgePreview {
  content: string
  mode: 'text' | 'parsed'
  truncated: boolean
  note: string
}

// ────────────────────────────── SSE 契约 ──────────────────────────────

/**
 * 知识状态流的事件 —— 对应后端 {@code KnowledgeStreamController}。
 *
 * <pre>
 * 后端 SseEmitter.event().name(...)   前端 type
 * ────────────────────────────────     ──────────
 * "ready"                                "ready"
 * "document"                             "document"
 * </pre>
 *
 * <p>⚠️ 两边没有编译期关联。后端那边有测试钉住帧契约，
 * 这边有 {@code sse.test.ts} 钉住解析 —— 两边都要有，缺一边就等于没钉。</p>
 */
export type KnowledgeStreamEvent =
  | { type: 'ready' }
  | { type: 'document'; document: KnowledgeDocumentVO }
  /**
   * ★ 站 39：连接建立时的【全量快照】——
   * 批量上传时 SSE 可能被打断，断线窗口内的状态变化会丢；
   * 重连后收到这一帧 ⇒ 整表替换 ⇒ 不用手动刷新。
   */
  | { type: 'snapshot'; documents: KnowledgeDocumentVO[] }

/* ── ★ 站 97：管理看板 ─────────────────────────────────────────── */

/** 核心 KPI（每个数都带口径）。 */
export interface DashboardOverview {
  turns: number
  sessions: number
  avgCostMs: number
  avgTokens: number
  avgToolCalls: number
  toolCalls: number
  toolFailures: number
  toolFailureRate: number
  degradedTurns: number
  degradeRate: number
  errorTurns: number
  avgClassifierMs: number
  avgClassifierTokens: number
  classifierShare: number
  /** 一条用例占多少比例（★ 小于它的差异不可解释）。 */
  resolution: number
  口径: string
}

/** 意图分布的一行。 */
export interface IntentStat {
  intent: string
  turns: number
  avg_cost_ms: number
}

/** 工具调用统计的一行。 */
export interface ToolStat {
  tool_name: string
  calls: number
  errors: number
  avg_cost_ms: number
}

/** 工具错误 Top N 的一行。 */
export interface ToolErrorStat {
  error_digest: string
  occurrences: number
  sample_tool: string
}

/** 按天趋势的一行。 */
export interface TimelinePoint {
  day: string
  turns: number
  avg_cost_ms: number
  avg_tokens: number
}

/* ── ★ 站 97：配置变更审计 ─────────────────────────────────────── */

/** 变更审计的一行。 */
export interface ChangeLogRow {
  /** ★ 站 100：变更前快照（JSON 文本）。 */
  beforeSnapshot?: string
  /** ★ 站 100：变更后快照（JSON 文本）。 */
  afterSnapshot?: string
  /** ★ 站 100：字段级差异（JSON 文本：[{"field","before","after"}]）。 */
  changeDiff?: string
  id: number
  userId: string
  bizType: string
  bizLabel: string | null
  operation: string
  operationLabel: string | null
  targetType: string | null
  targetId: string | null
  summary: string | null
  detail: string | null
  createTime: string | null
}

/** 变更审计分页结果。 */
export interface ChangeLogPage {
  rows: ChangeLogRow[]
  total: number
  limit: number
  offset: number
  口径: string
}

/** ★ 站 98：管理台看到的一行账号（★ 不含密码哈希）。 */
export interface AdminUserRow {
  userId: string
  username: string
  nickname?: string
  /** USER / ADMIN。 */
  role: string
  /** ACTIVE / DISABLED。 */
  status: string
  createTime?: string
  updateTime?: string
}

/** ★ 站 98：账号分页结果。 */
export interface UserPage {
  rows: AdminUserRow[]
  total: number
  limit: number
  offset: number
  /** 口径说明（分母是什么）。 */
  口径?: string
}
