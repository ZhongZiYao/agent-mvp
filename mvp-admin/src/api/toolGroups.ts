import { get, put } from './http'

/**
 * ★ 站 113（批次 C）：<b>技能（工具组）管理</b> API。
 *
 * <p>★ 「停用」是<b>真的生效</b>的：停用的组不进工具面 ⇒ 模型看不到、也调不到。</p>
 */

/** 一个技能（工具组）。 */
export interface SkillRow {
  /** 组名（base / order / refund …）。 */
  group: string
  label: string
  /** 是否启用。 */
  enabled: boolean
  /** 是否每轮默认激活。 */
  defaultActive: boolean
  /** 绑定的意图（★ 尚未接进路由判定）。 */
  boundIntents: string[]
  /** 组内工具清单。 */
  tools: string[]
  updatedBy?: string
  updateTime?: string
  /** 表里有没有这一行（没有 = 用的代码里的默认值）。 */
  configured: boolean
}

/** 技能列表。 */
export function fetchSkills(): Promise<{ rows: SkillRow[]; 口径?: string }> {
  return get<{ rows: SkillRow[]; 口径?: string }>('/api/admin/tool-groups')
}

/** 改一个技能。 */
export function updateSkill(
  group: string,
  payload: {
    label?: string
    enabled: boolean
    defaultActive: boolean
    boundIntents: string[]
    tools: string[]
  },
): Promise<unknown> {
  return put(`/api/admin/tool-groups/${encodeURIComponent(group)}`, payload)
}
