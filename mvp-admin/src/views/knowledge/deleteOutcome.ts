import type { KnowledgeDeleteOutcome } from '@/types/api'

/**
 * ★ 站 35：把「删除结果 ⇒ 该给管理员看什么」抽成**纯函数**，好让它能被单测覆盖。
 *
 * <p>★ 为什么抽出来：管理台没有视图层测试（不引 @vue/test-utils 这类新依赖），
 * 而这段判断恰恰是【语义上最要紧的一步】——
 * 「DB 删了但原文件没删」如果被显示成「已移除」，
 * 管理员就以为清干净了 ⇒ 对象存储只增不减（站 35 实测过：6 个无主对象）。
 * ⇒ 抽成纯函数 ⇒ 一条 vitest 就能把两个分支都钉住。</p>
 */

/** 给管理员看的提示：成功 / 告警。 */
export interface DeleteOutcomeMessage {
  type: 'success' | 'warning'
  message: string
}

/**
 * 删除结果 ⇒ 提示。
 *
 * @param outcome 后端返回的删除结果
 * @param removedText 删除成功时的文案
 */
export function describeDeleteOutcome(
  outcome: KnowledgeDeleteOutcome | null | undefined,
  removedText = '已移除',
): DeleteOutcomeMessage {
  if (!outcome || outcome.objectCleaned) {
    return { type: 'success', message: removedText }
  }
  return {
    type: 'warning',
    message:
      outcome.warning ??
      '文档已移除，但原文件清理失败，请联系运维清理对象存储',
  }
}
