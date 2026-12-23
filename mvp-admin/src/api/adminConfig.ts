import { del, get, post } from './http'

/**
 * ★ 站 108：<b>示例问题</b>与<b>查询词映射</b>的管理 API。
 */

/** 一条示例问题。 */
export interface SampleQuestionRow {
  question: string
  category?: string
  enabled: number
  updatedBy?: string
  updateTime?: string
}

/** 一条查询词映射。 */
export interface QueryMappingRow {
  id: number
  sourceTerm: string
  targetTerm: string
  /** exact / contains。 */
  matchType: string
  /** ★ 数字小的先命中。 */
  priority: number
  enabled: number
  remark?: string
  updatedBy?: string
  updateTime?: string
}

/** 示例问题列表。 */
export function fetchSampleQuestions(): Promise<{ rows: SampleQuestionRow[]; 口径?: string }> {
  return get<{ rows: SampleQuestionRow[]; 口径?: string }>('/api/admin/config/sample-questions')
}

/** 保存示例问题。 */
export function saveSampleQuestion(payload: {
  question: string
  category?: string
  enabled: boolean
}): Promise<unknown> {
  return post('/api/admin/config/sample-questions', payload)
}

/** 删示例问题。 */
export function deleteSampleQuestion(question: string): Promise<unknown> {
  return del(`/api/admin/config/sample-questions/${encodeURIComponent(question)}`)
}

/** 查询词映射列表。 */
export function fetchQueryMappings(): Promise<{ rows: QueryMappingRow[]; 口径?: string }> {
  return get<{ rows: QueryMappingRow[]; 口径?: string }>('/api/admin/config/query-mappings')
}

/** 保存查询词映射。 */
export function saveQueryMapping(payload: {
  id?: number
  sourceTerm: string
  targetTerm: string
  matchType?: string
  priority?: number
  enabled: boolean
  remark?: string
}): Promise<unknown> {
  return post('/api/admin/config/query-mappings', payload)
}

/** 删查询词映射。 */
export function deleteQueryMapping(id: number): Promise<unknown> {
  return del(`/api/admin/config/query-mappings/${id}`)
}
