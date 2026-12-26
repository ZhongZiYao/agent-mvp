<script setup lang="ts">
/**
 * ★ 站 107：<b>链路追踪管理台</b>。
 *
 * <p>回答「<b>这一轮到底发生了什么</b>」：走了哪个意图、调了哪些工具、失败没有、花了多少。</p>
 *
 * <p>★ 数据源是已有的两张轨迹表（零新增埋点）。</p>
 */
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  fetchTraceDetail,
  fetchTraceSessions,
  type TraceSessionRow,
  type TraceToolCallRow,
  type TraceTurnRow,
} from '@/api/traces'
import { fmtTime } from '@/views/knowledge/format'
import ConversationsPanel from '@/views/ops/ConversationsPanel.vue'
import { useRoute } from 'vue-router'

const rows = ref<TraceSessionRow[]>([])
const total = ref(0)
const offset = ref(0)
const limit = 20
const userId = ref('')
const loading = ref(false)
const failed = ref('')
const caliber = ref('')

/**
 * ★ 站 110（批次 A）：<b>「运行 / 会话」两个 tab</b>。
 *
 * <p>★ 旧的「会话与消息」是独立入口（{@code /conversations}），
 * 现在并进这一页的「会话」tab ⇒ 旧链接 301 到 {@code /traces?tab=sessions}。</p>
 */
const route = useRoute()
const activeTab = ref<string>(route.query.tab === 'sessions' ? 'sessions' : 'runs')

const drawerOpen = ref(false)
const detailTurns = ref<TraceTurnRow[]>([])
const detailToolCalls = ref<TraceToolCallRow[]>([])
const detailSession = ref('')

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const page = await fetchTraceSessions(limit, offset.value, userId.value || undefined)
    rows.value = page.rows ?? []
    total.value = page.total ?? 0
    caliber.value = page.口径 ?? ''
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function search(): void {
  offset.value = 0
  void load()
}

function onPage(page: number): void {
  offset.value = (page - 1) * limit
  void load()
}

async function openDetail(row: TraceSessionRow): Promise<void> {
  detailSession.value = row.sessionId
  drawerOpen.value = true
  try {
    const detail = await fetchTraceDetail(row.sessionId)
    detailTurns.value = detail.turns ?? []
    detailToolCalls.value = detail.toolCalls ?? []
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
    detailTurns.value = []
    detailToolCalls.value = []
  }
}

function asRow(row: unknown): TraceSessionRow {
  return row as TraceSessionRow
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">链路追踪</h2>
        <p class="page-sub">
          这一轮到底发生了什么：走了哪个意图、调了哪些工具、失败没有、花了多少。
          ★ 数据源是已有的轨迹表，零新增埋点。
        </p>
      </div>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <el-tabs v-model="activeTab" class="ops-tabs">
      <el-tab-pane label="运行" name="runs">
    <div class="toolbar ops-toolbar">
      <el-input
        v-model="userId"
        placeholder="按用户过滤"
        clearable
        class="ops-search"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button @click="search">查询</el-button>
      <span class="muted ops-caliber">{{ caliber }}</span>
    </div>

    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有链路轨迹">
        <el-table-column label="会话" min-width="190">
          <template #default="{ row }">
            <div class="row-title">{{ asRow(row).sessionId }}</div>
            <div class="mono muted">{{ asRow(row).userId }}</div>
          </template>
        </el-table-column>
        <el-table-column label="轮次" width="70">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).turns }}</span>
          </template>
        </el-table-column>
        <el-table-column label="模型调用" width="90">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).modelCalls }}</span>
          </template>
        </el-table-column>
        <el-table-column label="工具 / 失败" width="100">
          <template #default="{ row }">
            <span class="mono">{{ asRow(row).toolCalls }}</span>
            <span class="mono" :class="{ bad: asRow(row).toolFailures > 0 }">
              / {{ asRow(row).toolFailures }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="token" width="110">
          <template #default="{ row }">
            <span class="mono muted">
              {{ asRow(row).promptTokens }}+{{ asRow(row).completionTokens }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="平均耗时" width="100">
          <template #default="{ row }">
            <span class="mono muted">{{ asRow(row).avgCostMs }} ms</span>
          </template>
        </el-table-column>
        <el-table-column label="最近" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(asRow(row).lastTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(asRow(row))">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="ops-pager">
        <el-button size="small" :disabled="offset === 0" @click="onPage(Math.max(1, offset / limit))">
          上一页
        </el-button>
        <span class="mono muted ops-count">
          {{ rows.length ? offset + 1 : 0 }} - {{ offset + rows.length }} / {{ total }}
        </span>
        <el-button
          size="small"
          :disabled="offset + rows.length >= total"
          @click="onPage(offset / limit + 2)"
        >
          下一页
        </el-button>
      </div>
    </div>

    <!-- 详情 -->
      </el-tab-pane>

      <el-tab-pane label="会话" name="sessions">
        <ConversationsPanel />
      </el-tab-pane>
    </el-tabs>

    <el-drawer v-model="drawerOpen" size="680px" title="链路详情">
      <p class="mono muted ops-detail-id">{{ detailSession }}</p>

      <h4 class="ops-sub">每一轮</h4>
      <el-table :data="detailTurns" size="small" empty-text="没有轮次记录" max-height="260">
        <el-table-column label="意图" width="110">
          <template #default="{ row }">{{ row.routingIntent || '—' }}</template>
        </el-table-column>
        <el-table-column label="来源" width="100">
          <template #default="{ row }">{{ row.routingSource || '—' }}</template>
        </el-table-column>
        <el-table-column label="工具" width="90">
          <template #default="{ row }">
            <span class="mono">{{ row.toolCalls }}</span>
            <span v-if="row.toolFailures" class="mono bad">/ {{ row.toolFailures }}</span>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">
            <span class="mono muted">{{ row.costMs }} ms</span>
          </template>
        </el-table-column>
        <el-table-column label="token" width="100">
          <template #default="{ row }">
            <span class="mono muted">
              {{ row.promptTokens }}+{{ row.completionTokens }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="错误" min-width="140">
          <template #default="{ row }">
            <span class="bad-text">{{ row.error || '—' }}</span>
          </template>
        </el-table-column>
      </el-table>

      <h4 class="ops-sub">工具调用</h4>
      <el-table :data="detailToolCalls" size="small" empty-text="没有工具调用" max-height="260">
        <el-table-column label="工具" width="160">
          <template #default="{ row }">
            <span class="op">{{ row.toolName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">{{ row.status || '—' }}</template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">
            <span class="mono muted">{{ row.costMs }} ms</span>
          </template>
        </el-table-column>
        <el-table-column label="错误" min-width="160">
          <template #default="{ row }">
            <span class="bad-text">{{ row.error || '—' }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>
  </section>
</template>

<style scoped>
.ops {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ops-alert {
  margin: 0;
}

.ops-toolbar {
  margin-bottom: -4px;
}

.ops-search {
  width: 260px;
  max-width: 100%;
}

.ops-caliber {
  font-size: 12px;
}

.row-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ops-ink);
}

.bad,
.bad-text {
  color: var(--ops-bad);
}

.op {
  font-size: 12px;
  font-weight: 600;
  color: var(--ops-brand-ink);
}

.ops-pager {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-top: 1px solid var(--ops-line-soft);
}

.ops-count {
  font-size: 12px;
}

.ops-detail-id {
  margin: 0 0 10px;
  font-size: 12px;
}

.ops-sub {
  margin: 14px 0 8px;
  font-size: 13px;
  font-weight: 600;
}
</style>
