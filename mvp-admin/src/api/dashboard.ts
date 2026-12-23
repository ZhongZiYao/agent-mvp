import { get } from './http'
import type {
  ChangeLogPage,
  DashboardOverview,
  IntentStat,
  TimelinePoint,
  ToolErrorStat,
  ToolStat,
} from '@/types/api'

/**
 * ★ 站 97：管理看板 / 变更审计的 API。
 *
 * <p>★ 全部走 {@link ./http} 的统一出入口（401 / 403 处理只有一处逻辑）。</p>
 */

/** 核心 KPI（含口径与分辨率）。 */
export function fetchOverview(): Promise<DashboardOverview> {
  return get<DashboardOverview>('/api/admin/dashboard/overview')
}

/** 意图分布。 */
export function fetchIntents(): Promise<IntentStat[]> {
  return get<IntentStat[]>('/api/admin/dashboard/intents')
}

/** 工具调用统计。 */
export function fetchTools(): Promise<ToolStat[]> {
  return get<ToolStat[]>('/api/admin/dashboard/tools')
}

/** 工具错误 Top N。 */
export function fetchToolErrors(): Promise<ToolErrorStat[]> {
  return get<ToolErrorStat[]>('/api/admin/dashboard/tool-errors')
}

/** 按天趋势（正序）。 */
export function fetchTimeline(): Promise<TimelinePoint[]> {
  return get<TimelinePoint[]>('/api/admin/dashboard/timeline')
}

/** 配置变更审计（分页）。 */
export function fetchChanges(
  limit = 20,
  offset = 0,
  bizType?: string,
): Promise<ChangeLogPage> {
  const query = new URLSearchParams({ limit: String(limit), offset: String(offset) })
  if (bizType) query.set('bizType', bizType)
  return get<ChangeLogPage>(`/api/admin/changes?${query.toString()}`)
}
