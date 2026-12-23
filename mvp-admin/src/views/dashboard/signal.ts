import type { DashboardOverview } from '@/types/api'

/**
 * ★ 站 100：<b>健康度信号带</b>的口径（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <h3>★ 这一条是这一站的「记忆点」</h3>
 * <p>其它页面都刻意克制（细线、留白、少颜色）⇒ 唯一用力的一处放在这里：
 * 一条<b>横向色带</b>把「正常 / 降级 / 错误」三段轮次压成一眼可读的比例。</p>
 *
 * <p>★ 分母 = <b>全部轮次</b>（{@code overview.turns}）⇒ 三段之和恒等于 1
 * ⇒ 色带的长度就是真实的轮次构成，不是「相对占比」的再归一化。</p>
 */

/** 色带的一段。 */
export interface SignalSegment {
  key: string
  label: string
  /** 轮次数。 */
  value: number
  /** 占全部轮次的比例（0~1）。 */
  ratio: number
  kind: 'good' | 'warn' | 'bad' | 'idle'
}

/** 信号带。 */
export interface Signal {
  segments: SignalSegment[]
  /** 分母（全部轮次）。 */
  total: number
}

/**
 * 由看板总览算出信号带。
 *
 * <p>★ 口径：正常 = 总轮次 − 降级轮次 − 错误轮次。
 * 若后端给的降级 + 错误超过总轮次（口径打架），<b>正常段记 0</b>
 * ⇒ 宁可少一段，也不要出现负数比例。</p>
 */
export function buildSignal(overview: DashboardOverview | null): Signal {
  if (!overview) {
    return { segments: [], total: 0 }
  }
  const total = overview.turns
  if (!total || total <= 0) {
    return { segments: [], total: 0 }
  }
  const degraded = overview.degradedTurns
  const errors = overview.errorTurns
  const normal = Math.max(0, total - degraded - errors)
  const segments: SignalSegment[] = [
    { key: 'normal', label: '正常', value: normal, ratio: normal / total, kind: 'good' },
    { key: 'degraded', label: '分类降级', value: degraded, ratio: degraded / total, kind: 'warn' },
    { key: 'error', label: '错误', value: errors, ratio: errors / total, kind: 'bad' },
  ]
  return { segments, total }
}

/** 一句话说明（★ 带口径，避免把色带当成「好看」的装饰）。 */
export function signalNote(signal: Signal): string {
  if (!signal.total) {
    return '还没有轮次数据。'
  }
  const degraded = signal.segments.find((item) => item.key === 'degraded')?.value ?? 0
  const errors = signal.segments.find((item) => item.key === 'error')?.value ?? 0
  if (degraded === 0 && errors === 0) {
    return `全部 ${signal.total} 轮正常完成，没有降级与错误。`
  }
  return `分母 = 全部 ${signal.total} 轮；其中降级 ${degraded} 轮（用户白等一次）、错误 ${errors} 轮。`
}
