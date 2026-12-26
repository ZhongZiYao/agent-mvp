<script setup lang="ts">
/**
 * ★ 站 103：<b>知识运营闭环</b>（未命中缺口 → 候选 → 审批 → 发布）。
 *
 * <h3>★ 这一页是「端点早就有了、只是没摆到界面上」</h3>
 * <p>缺口与候选的闭环（站 84 那批做的）此前只能靠接口调用
 * ⇒ 运营看不见、也用不上 ⇒ 这一页把它变成<b>能点的流程</b>。</p>
 *
 * <p>★ 页面同时展示<b>飞轮指标</b>（缺口→候选→发布的转化率），
 * 因为「有多少缺口、转化了多少」比「有多少条记录」更能回答「知识运营有没有在转」。</p>
 */
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  approveCandidate,
  fetchCandidates,
  fetchFlywheelMetrics,
  fetchGaps,
  publishCandidate,
  rejectCandidate,
  type CandidateRow,
  type GapRow,
} from '@/api/knowledgeOps'
import { useAuthStore } from '@/store/auth'
import { flattenMetrics } from './flywheel'
import { fmtTime } from '@/views/knowledge/format'

const auth = useAuthStore()

const gaps = ref<GapRow[]>([])
const candidates = ref<CandidateRow[]>([])
const metrics = ref<Record<string, unknown> | null>(null)
const loading = ref(false)
const failed = ref('')

const metricCells = computed(() => flattenMetrics(metrics.value))
const metricNotes = computed(() => {
  const notes = new Set<string>()
  for (const cell of metricCells.value) {
    if (cell.note) {
      notes.add(cell.note)
    }
  }
  return [...notes]
})

async function load(): Promise<void> {
  loading.value = true
  failed.value = ''
  try {
    const [g, c, m] = await Promise.all([fetchGaps(), fetchCandidates(), fetchFlywheelMetrics()])
    gaps.value = g ?? []
    candidates.value = c ?? []
    metrics.value = m
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

async function approve(row: CandidateRow): Promise<void> {
  try {
    await approveCandidate(row.id, auth.user?.username ?? 'admin')
    ElMessage.success('候选已通过')
    await load()
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  }
}

async function reject(row: CandidateRow): Promise<void> {
  try {
    const { value } = await ElMessageBox.prompt('驳回理由（会记进候选的备注）', '驳回候选', {
      inputPlaceholder: '例如：与现有政策冲突',
    })
    await rejectCandidate(row.id, auth.user?.username ?? 'admin', value)
    ElMessage.success('候选已驳回')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

async function publish(row: CandidateRow): Promise<void> {
  try {
    await ElMessageBox.confirm('发布后候选内容会写入知识库并进入召回。确定发布？', '发布候选', {
      type: 'warning',
    })
    await publishCandidate(row.id)
    ElMessage.success('候选已发布')
    await load()
  } catch (e) {
    if (e instanceof Error && e.message) {
      ElMessage.error(e.message)
    }
  }
}

function asCandidate(row: unknown): CandidateRow {
  return row as CandidateRow
}

onMounted(load)
</script>

<template>
  <section class="ops">
    <header class="page-head">
      <div>
        <h2 class="page-title">知识运营</h2>
        <p class="page-sub">
          闭环：<b>用户没问着的（缺口）→ 派生成候选 → 人工审批 → 发布进知识库</b>。
          ★ 这套端点早就有了，这一页是把它<b>摆到界面上</b>。
        </p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="ops-alert" />

    <!-- 飞轮指标 -->
    <div class="metrics ops-metrics">
      <div v-for="cell in metricCells" :key="`${cell.group}-${cell.key}`" class="metric">
        <div class="metric-label">{{ cell.label }}</div>
        <div class="metric-value">{{ cell.value }}</div>
        <div class="metric-note">{{ cell.group }}</div>
      </div>
    </div>
    <ul v-if="metricNotes.length" class="ops-notes">
      <li v-for="(note, index) in metricNotes" :key="index">{{ note }}</li>
    </ul>

    <div class="panel">
      <el-tabs>
        <!-- 缺口 -->
        <el-tab-pane :label="`未命中缺口（${gaps.length}）`">
          <el-table :data="gaps" size="small" empty-text="还没有记录到未命中缺口">
            <el-table-column label="用户问的" min-width="260">
              <template #default="{ row }">
                <div class="row-title">{{ row.question }}</div>
                <div class="mono muted">{{ row.sessionId || '—' }}</div>
              </template>
            </el-table-column>
            <el-table-column label="分类" width="110">
              <template #default="{ row }">{{ row.category || '—' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <span class="op">{{ row.status }}</span>
              </template>
            </el-table-column>
            <el-table-column label="候选" width="80">
              <template #default="{ row }">
                <span class="mono muted">{{ row.candidateId ?? '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="时间" width="120">
              <template #default="{ row }">
                <span class="mono muted">{{ fmtTime(row.createTime) }}</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 候选 -->
        <el-tab-pane :label="`知识候选（${candidates.length}）`">
          <el-table :data="candidates" size="small" empty-text="还没有候选">
            <el-table-column label="候选内容" min-width="280">
              <template #default="{ row }">
                <div class="row-title">{{ asCandidate(row).title || '（无标题）' }}</div>
                <div class="row-summary">{{ asCandidate(row).content }}</div>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <span class="op">{{ asCandidate(row).status }}</span>
              </template>
            </el-table-column>
            <el-table-column label="审核人" width="110">
              <template #default="{ row }">
                <span class="mono muted">{{ asCandidate(row).reviewer || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  :disabled="asCandidate(row).status !== 'PENDING'"
                  @click="approve(asCandidate(row))"
                >
                  通过
                </el-button>
                <el-button
                  link
                  :disabled="asCandidate(row).status !== 'PENDING'"
                  @click="reject(asCandidate(row))"
                >
                  驳回
                </el-button>
                <el-button
                  link
                  type="danger"
                  :disabled="asCandidate(row).status !== 'APPROVED'"
                  @click="publish(asCandidate(row))"
                >
                  发布
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </div>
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

.ops-metrics {
  margin: 0;
}

.ops-notes {
  margin: -8px 0 0;
  padding-left: 18px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--ops-slate);
}

.row-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ops-ink);
}

.row-summary {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--ops-slate);
  max-height: 3.2em;
  overflow: hidden;
}

.op {
  font-size: 12px;
  font-weight: 600;
  color: var(--ops-brand-ink);
}
</style>
