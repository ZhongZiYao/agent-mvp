<script setup lang="ts">
/**
 * ★ 站 97/100：管理看板（★ 站 100 做了视觉升级）。
 *
 * <p>★ 数据源只有已有的调用轨迹（cs_turn_trace / cs_tool_call_trace）
 * ⇒ <b>不新增任何埋点</b>，只是把留痕聚合成「现在怎么样」。</p>
 *
 * <p>★ 每个数字旁边都带口径（分母 / 分子），且顶部显示 resolution
 * （一条用例占多少比例）⇒ 防止把噪声看成趋势（★ 站 81 的纪律）。</p>
 */
import { computed, onMounted, ref } from 'vue'
import {
  fetchIntents,
  fetchOverview,
  fetchTimeline,
  fetchToolErrors,
  fetchTools,
} from '@/api/dashboard'
import type {
  DashboardOverview,
  IntentStat,
  TimelinePoint,
  ToolErrorStat,
  ToolStat,
} from '@/types/api'
// ★ 站 97：口径展示抽成纯函数（可单测）⇒ 页面只负责渲染
import { buildKpiCards, formatMs, resolutionHint } from './metrics'
// ★ 站 100：健康度信号带（这一站唯一用力的一处）
import { buildSignal, signalNote } from './signal'

const overview = ref<DashboardOverview | null>(null)
const intents = ref<IntentStat[]>([])
const tools = ref<ToolStat[]>([])
const toolErrors = ref<ToolErrorStat[]>([])
const timeline = ref<TimelinePoint[]>([])
const loading = ref(false)
const failed = ref('')

const signal = computed(() => buildSignal(overview.value))
const kpis = computed(() => (overview.value ? buildKpiCards(overview.value) : []))

async function load() {
  loading.value = true
  failed.value = ''
  try {
    const [o, i, t, e, tl] = await Promise.all([
      fetchOverview(),
      fetchIntents(),
      fetchTools(),
      fetchToolErrors(),
      fetchTimeline(),
    ])
    overview.value = o
    intents.value = i
    tools.value = t
    toolErrors.value = e
    timeline.value = tl
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <section class="dash">
    <header class="page-head">
      <div>
        <h2 class="page-title">管理看板</h2>
        <p class="page-sub">
          数据源是已有的调用轨迹（cs_turn_trace / cs_tool_call_trace），
          <b>不新增任何埋点</b>，只把留痕聚合成「现在怎么样」。
        </p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="dash-alert" />

    <template v-if="overview">
      <!-- ★ 站 100：信号带 —— 一眼看到「健康度」，而不是先读六个数字 -->
      <div class="panel signal-panel">
        <div class="signal-head">
          <span class="signal-title">轮次构成</span>
          <span class="signal-note">{{ signalNote(signal) }}</span>
        </div>
        <div class="signal">
          <div
            v-for="seg in signal.segments"
            :key="seg.key"
            class="signal-seg"
            :class="seg.kind"
            :style="{ flexGrow: seg.value > 0 ? seg.ratio : 0 }"
            :title="`${seg.label} ${seg.value} 轮（${(seg.ratio * 100).toFixed(1)}%）`"
          ></div>
        </div>
        <div class="signal-legend">
          <span v-for="seg in signal.segments" :key="seg.key" class="legend-item">
            <i class="dot" :class="seg.kind"></i>{{ seg.label }}
            <b class="mono">{{ seg.value }}</b>
          </span>
        </div>
      </div>

      <!-- 指标条：一行数字，用分隔线而不是一堆卡片 -->
      <div class="metrics dash-metrics">
        <div v-for="card in kpis" :key="card.label" class="metric">
          <div class="metric-label">{{ card.label }}</div>
          <div class="metric-value">{{ card.value }}</div>
          <div class="metric-note">{{ card.sub }}</div>
        </div>
      </div>

      <p class="dash-note">
        口径：{{ overview.口径 }} —— {{ resolutionHint(overview) }}
      </p>

      <div class="dash-grid">
        <div class="panel">
          <div class="panel-head">
            <h3 class="panel-title">意图分布</h3>
            <span class="muted">分类器给出结论的轮次</span>
          </div>
          <el-table :data="intents" size="small" empty-text="暂无数据">
            <el-table-column prop="intent" label="意图" />
            <el-table-column prop="turns" label="轮次" width="80" />
            <el-table-column label="平均耗时" width="110">
              <template #default="{ row }">{{ formatMs(row.avg_cost_ms) }}</template>
            </el-table-column>
          </el-table>
        </div>

        <div class="panel">
          <div class="panel-head">
            <h3 class="panel-title">工具调用 Top</h3>
            <span class="muted">按调用次数</span>
          </div>
          <el-table :data="tools" size="small" empty-text="暂无数据">
            <el-table-column prop="tool_name" label="工具" />
            <el-table-column prop="calls" label="调用" width="80" />
            <el-table-column prop="errors" label="失败" width="80" />
            <el-table-column label="平均耗时" width="110">
              <template #default="{ row }">{{ formatMs(row.avg_cost_ms) }}</template>
            </el-table-column>
          </el-table>
        </div>

        <div class="panel">
          <div class="panel-head">
            <h3 class="panel-title">工具错误 Top 10</h3>
            <span class="muted">失败才有内容</span>
          </div>
          <el-table :data="toolErrors" size="small" empty-text="暂无错误">
            <el-table-column prop="sample_tool" label="样例工具" width="150" />
            <el-table-column prop="occurrences" label="次数" width="80" />
            <el-table-column prop="error_digest" label="错误摘要" show-overflow-tooltip />
          </el-table>
        </div>

        <div class="panel">
          <div class="panel-head">
            <h3 class="panel-title">按天趋势</h3>
            <span class="muted">最近 30 天</span>
          </div>
          <el-table :data="timeline" size="small" empty-text="暂无数据" max-height="320">
            <el-table-column prop="day" label="日期" />
            <el-table-column prop="turns" label="轮次" width="80" />
            <el-table-column label="平均耗时" width="110">
              <template #default="{ row }">{{ formatMs(row.avg_cost_ms) }}</template>
            </el-table-column>
            <el-table-column label="平均 token" width="110">
              <template #default="{ row }">{{ row.avg_tokens }}</template>
            </el-table-column>
          </el-table>
        </div>
      </div>
    </template>

    <el-skeleton v-else :rows="6" animated />
  </section>
</template>

<style scoped>
.dash {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.dash-alert {
  margin: 0;
}

/* ── 信号带 ─────────────────────────────────────────────────────────── */
.signal-panel {
  padding: 14px 16px 12px;
}

.signal-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.signal-title {
  font-size: 13px;
  font-weight: 600;
}

.signal-note {
  font-size: 12px;
  color: var(--ops-slate);
}

.signal {
  display: flex;
  height: 10px;
  border-radius: 999px;
  overflow: hidden;
  background: var(--ops-line-soft);
}

.signal-seg {
  height: 100%;
  min-width: 0;
}

.signal-seg.good {
  background: var(--ops-good);
}

.signal-seg.warn {
  background: var(--ops-warn);
}

.signal-seg.bad {
  background: var(--ops-bad);
}

.signal-seg.idle {
  background: var(--ops-line);
}

.signal-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--ops-slate);
}

.legend-item b {
  margin-left: 4px;
  color: var(--ops-ink);
}

.dash-metrics {
  margin: 0;
}

.dash-note {
  margin: -6px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ops-slate);
}

/* ── 两列面板 ───────────────────────────────────────────────────────── */
.dash-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(360px, 1fr));
  gap: 16px;
}
</style>
