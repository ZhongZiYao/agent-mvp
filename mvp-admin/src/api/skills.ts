import { del, get, post, put } from './http'

/**
 * ★ 站 114（批次 C）：<b>技能（Skill）</b>管理 API。
 *
 * <p>★ 技能 = 写给模型看的办事手册：名称 / 标识 / 适用场景 / 正文（Markdown）/
 * 勾选「加载后解锁的工具」。</p>
 * <p>★ 清单每轮给模型，正文只在模型主动加载时进上下文。</p>
 */

/** 一个技能（列表里【不带正文】）。 */
export interface SkillRow {
  skillCode: string
  name: string
  /** 适用场景（★ 模型靠它判断什么时候该加载这本手册）。 */
  description: string
  sortOrder?: number
  enabled: boolean
  /** 加载后解锁的工具。 */
  toolIds: string[]
  updatedBy?: string
  updateTime?: string
}

/** 技能详情（★ 带正文）。 */
export interface SkillDetail extends SkillRow {
  found: boolean
  /** 技能正文（Markdown 手册）。 */
  content: string
}

/** 一个工具分组（★ 技能页勾工具时按组展示）。 */
export interface ToolOptionGroup {
  group: string
  label?: string
  tools: string[]
}

/** 技能列表。 */
export function fetchSkills(): Promise<{ rows: SkillRow[]; 口径?: string }> {
  return get<{ rows: SkillRow[]; 口径?: string }>('/api/admin/skills')
}

/** 技能详情（带正文）。 */
export function fetchSkill(code: string): Promise<SkillDetail> {
  return get<SkillDetail>(`/api/admin/skills/${encodeURIComponent(code)}`)
}

/** 工具选项（★ 真实工具目录，不是写死的清单）。 */
export function fetchSkillToolOptions(): Promise<ToolOptionGroup[]> {
  return get<ToolOptionGroup[]>('/api/admin/skills/tool-options')
}

/** 新建技能。 */
export function createSkill(payload: {
  skillCode: string
  name: string
  description: string
  content: string
  toolIds: string[]
  sortOrder?: number
  enabled?: boolean
}): Promise<{ skillCode: string }> {
  return post('/api/admin/skills', payload)
}

/** 改技能（★ 标识不可改）。 */
export function updateSkill(
  code: string,
  payload: {
    name: string
    description: string
    content: string
    toolIds: string[]
    sortOrder?: number
    enabled?: boolean
  },
): Promise<{ skillCode: string }> {
  return put(`/api/admin/skills/${encodeURIComponent(code)}`, payload)
}

/** 删技能。 */
export function deleteSkill(code: string): Promise<unknown> {
  return del(`/api/admin/skills/${encodeURIComponent(code)}`)
}

/** 启用 / 停用。 */
export function setSkillEnabled(code: string, enabled: boolean): Promise<unknown> {
  return post(
    `/api/admin/skills/${encodeURIComponent(code)}/enabled?enabled=${enabled ? 'true' : 'false'}`,
    {},
  )
}
