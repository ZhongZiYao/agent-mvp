<script setup lang="ts">
/**
 * ★ 站 97：管理看板（对齐 ragent 的 Dashboard）。
 *
 * <p>★ 数据源只有已有的调用轨迹（cs_turn_trace / cs_tool_call_trace）
 * ⇒ <b>不新增任何埋点</b>，只是把留痕聚合成「现在怎么样」。</p>
 *
 * <p>★ 每个数字旁边都带口径（分母 / 分子），且顶部显示 resolution
 * （一条用例占多少比例）⇒ 防止把噪声看成趋势（★ 站 81 的纪律）。</p>
 */
import { onMounted, ref } from 'vue'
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

const overview = ref<DashboardOverview | null>(null)
const intents = ref<IntentStat[]>([])
const tools = ref<ToolStat[]>([])
const toolErrors = ref<ToolErrorStat[]>([])
const timeline = ref<TimelinePoint[]>([])
const loading = ref(false)
const failed = ref('')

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
    <header class="dash-head">
      <div>
        <h2 class="dash-title">管理看板</h2>
        <p class="dash-sub">
          数据源：已有的调用轨迹（cs_turn_trace / cs_tool_call_trace），
          <b>不新增任何埋点</b>，只把留痕聚合成「现在怎么样」。
        </p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="dash-alert" />

    <template v-if="overview">
      <el-alert
        type="info"
        :closable="false"
        class="dash-alert"
        :title="`口径：${overview.口径}`"
      >
        <template #default>
          <span class="dash-note">{{ resolutionHint(overview) }}</span>
        </template>
      </el-alert>

      <el-row :gutter="12" class="dash-kpis">
        <el-col
          v-for="card in overview ? buildKpiCards(overview) : []"
          :key="card.label"
          :xs="12"
          :sm="8"
          :md="4"
        >
          <el-card shadow="never" class="kpi">
            <div class="kpi-label">{{ card.label }}</div>
            <div class="kpi-value">{{ card.value }}</div>
            <div class="kpi-sub">{{ card.sub }}</div>
          </el-card>
        </el-col>
      </el-row>

      <el-row :gutter="12">
        <el-col :md="12">
          <el-card shadow="never">
            <template #header>意图分布（分类器给出结论的轮次）</template>
            <el-table :data="intents" size="small" empty-text="暂无数据">
              <el-table-column prop="intent" label="意图" />
              <el-table-column prop="turns" label="轮次" width="90" />
              <el-table-column label="平均耗时" width="110">
                <template #default="{ row }">{{ formatMs(row.avg_cost_ms) }}</template>
              </el-table-column>
            </el-table>
          </el-card>
        </el-col>
        <el-col :md="12">
          <el-card shadow="never">
            <template #header>工具调用 Top</template>
            <el-table :data="tools" size="small" empty-text="暂无数据">
              <el-table-column prop="tool_name" label="工具" />
              <el-table-column prop="calls" label="调用" width="80" />
              <el-table-column prop="errors" label="失败" width="80" />
              <el-table-column label="平均耗时" width="110">
                <template #default="{ row }">{{ formatMs(row.avg_cost_ms) }}</template>
              </el-table-column>
            </el-table>
          </el-card>
        </el-col>
      </el-row>

      <el-row :gutter="12">
        <el-col :md="12">
          <el-card shadow="never">
            <template #header>工具错误 Top 10</template>
            <el-table :data="toolErrors" size="small" empty-text="暂无错误（工具失败时这里会有内容）">
              <el-table-column prop="sample_tool" label="样例工具" width="150" />
              <el-table-column prop="occurrences" label="次数" width="80" />
              <el-table-column prop="error_digest" label="错误摘要" show-overflow-tooltip />
            </el-table>
          </el-card>
        </el-col>
        <el-col :md="12">
          <el-card shadow="never">
            <template #header>按天趋势（最近 30 天）</template>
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
          </el-card>
        </el-col>
      </el-row>
    </template>

    <el-skeleton v-else :rows="6" animated />
  </section>
</template>

<style scoped>
.dash {
  padding: 16px;
}

.dash-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 12px;
}

.dash-title {
  margin: 0 0 4px;
  font-size: 18px;
}

.dash-sub {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  max-width: 720px;
}

.dash-alert {
  margin-bottom: 12px;
}

.dash-note {
  font-size: 12px;
}

.dash-kpis {
  margin-bottom: 12px;
}

.kpi {
  margin-bottom: 12px;
}

.kpi-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.kpi-value {
  font-size: 22px;
  font-weight: 600;
  line-height: 1.4;
}

.kpi-sub {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
}
</style>
