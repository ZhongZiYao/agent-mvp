import type { DashboardOverview } from '@/types/api'

/**
 * ★ 站 97：看板的展示口径（★ 抽成纯函数 ⇒ 可单测）。
 *
 * <p>★ 为什么抽出来：看板最容易出问题的地方不是取数，是<b>「这个数怎么读」</b>
 * —— 分母是什么、百分比怎么算、空值怎么显示。
 * ⇒ 抽成纯函数后，这些口径可以<b>被测试钉住</b>，
 * 而不是「页面上看着差不多」。</p>
 */

/** 毫秒 → 人话（空值显示占位符）。 */
export function formatMs(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—'
  if (value === 0) return '0 毫秒'
  return value >= 1000 ? `${(value / 1000).toFixed(1)} 秒` : `${value} 毫秒`
}

/** 比率 → 百分比。 */
export function formatPct(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return '—'
  return `${(value * 100).toFixed(1)}%`
}

/** 一个 KPI 卡片。 */
export interface KpiCard {
  label: string
  value: string
  sub: string
}

/**
 * KPI 卡片列表。
 *
 * <p>★ 每个卡片的 sub 都写清<b>分母</b>（这是站 81 的纪律：数字必须带口径）。</p>
 */
export function buildKpiCards(overview: DashboardOverview): KpiCard[] {
  return [
    {
      label: '总轮次',
      value: String(overview.turns),
      sub: `${overview.sessions} 个会话`,
    },
    {
      label: '平均整轮耗时',
      value: formatMs(overview.avgCostMs),
      sub: `含分类器 ${formatMs(overview.avgClassifierMs)}`,
    },
    {
      label: '平均 token',
      value: String(overview.avgTokens),
      sub: `分类器另占 ${overview.avgClassifierTokens}`,
    },
    {
      label: '工具调用 / 轮',
      value: overview.avgToolCalls.toFixed(2),
      sub: `失败率 ${formatPct(overview.toolFailureRate)}（失败 ÷ 全部调用）`,
    },
    {
      label: '分类降级率',
      value: formatPct(overview.degradeRate),
      sub: `${overview.degradedTurns} 轮白等了一次超时（降级 ÷ 全部轮次）`,
    },
    {
      label: '分类器耗时占比',
      value: formatPct(overview.classifierShare),
      sub: '分类器平均耗时 ÷ 整轮平均耗时',
    },
  ]
}

/**
 * ★ 分辨率提示（一条轮次占多少比例）。
 *
 * <p>★ 为什么要在看板上写这个：小于一条轮次的差异<b>不可解释</b>
 * —— 没有这句话，看板上的小波动会被当成趋势。</p>
 */
export function resolutionHint(overview: DashboardOverview): string {
  if (!overview.turns) {
    return '还没有轮次数据。'
  }
  return `一条轮次占 ${formatPct(overview.resolution)} —— 小于它的差异不可解释，别当成趋势。`
}
