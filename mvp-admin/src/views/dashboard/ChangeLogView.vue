<script setup lang="ts">
/**
 * ★ 站 97/100：配置变更审计（★ 站 100 补上【字段级差异】）。
 *
 * <p>★ 与「对话链路审计」是两笔账：这一页答的是
 * <b>「谁、在什么时候、改了什么」</b> ⇒ 没有它，
 * 「上周改了啥导致线上变了」就查不了。</p>
 *
 * <p>★ 站 100 的增量：一句话摘要<b>回答不了</b>「哪一句被改了」
 * ⇒ 审计开始记<b>变更前 / 变更后 / 逐字段差异</b>
 * ⇒ 这一页多了一个详情抽屉。</p>
 */
import { computed, onMounted, ref } from 'vue'
import { fetchChanges } from '@/api/dashboard'
import type { ChangeLogPage, ChangeLogRow } from '@/types/api'
import { fieldLabel, parseDiff, valueText } from './changeDiff'
import { fmtTime } from '@/views/knowledge/format'
import DialogAuditPanel from '@/views/ops/DialogAuditPanel.vue'
import { useRoute } from 'vue-router'

const page = ref<ChangeLogPage | null>(null)
const rows = ref<ChangeLogRow[]>([])
const total = ref(0)
const offset = ref(0)
const limit = 20
const bizType = ref('')
const loading = ref(false)
const failed = ref('')

/**
 * ★ 站 110（批次 A）：<b>「变更 / 对话审计」两个 tab</b>。
 *
 * <p>★ 旧的「对话审计」是独立入口（{@code /dialog-audit}），
 * 现在并进这一页的「对话审计」tab ⇒ 旧链接 301 到 {@code /changes?tab=dialog}。</p>
 */
const route = useRoute()
const activeTab = ref<string>(route.query.tab === 'dialog' ? 'dialog' : 'changes')

/** 详情抽屉。 */
const detailOpen = ref(false)
const detail = ref<ChangeLogRow | null>(null)

/** 变更类别（空 = 全部）。 */
const BIZ_TYPES = [
  { value: '', label: '全部' },
  { value: 'KNOWLEDGE', label: '知识库' },
  { value: 'KNOWLEDGE_CHUNK', label: '知识块' },
  { value: 'PROMPT', label: '提示词' },
  { value: 'TOOL', label: '工具面' },
  { value: 'MODEL', label: '模型' },
  { value: 'SETTING', label: '系统设置' },
  { value: 'ACCOUNT', label: '账号与角色' },
]

const diffRows = computed(() => parseDiff(detail.value?.changeDiff))

async function load() {
  loading.value = true
  failed.value = ''
  try {
    const result = await fetchChanges(limit, offset.value, bizType.value || undefined)
    page.value = result
    rows.value = result.rows
    total.value = result.total
  } catch (e) {
    failed.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function go(delta: number) {
  const next = Math.max(0, offset.value + delta * limit)
  offset.value = next
  void load()
}

function openDetail(row: ChangeLogRow) {
  detail.value = row
  detailOpen.value = true
}

/** 表格插槽里的 row 是 Element Plus 的 DefaultRow ⇒ 收口在一处断言。 */
function asRow(row: unknown): ChangeLogRow {
  return row as ChangeLogRow
}

onMounted(load)
</script>

<template>
  <section class="changes">
    <header class="page-head">
      <div>
        <h2 class="page-title">变更审计</h2>
        <p class="page-sub">
          答的是「<b>谁、在什么时候、改了什么</b>」——与「对话链路审计」是两笔账。
          ★ 有差异的记录点「详情」能看到<b>逐字段</b>的改动前后。
          <span v-if="page"> {{ page.口径 }}</span>
        </p>
      </div>
      <el-select v-model="bizType" style="width: 150px" @change="((offset = 0), load())">
        <el-option
          v-for="option in BIZ_TYPES"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
    </header>

    <el-alert v-if="failed" type="error" :closable="false" :title="failed" class="changes-alert" />

    <el-tabs v-model="activeTab" class="changes-tabs">
      <el-tab-pane label="变更" name="changes">
    <div class="panel">
      <el-table :data="rows" v-loading="loading" size="small" empty-text="还没有变更记录">
        <el-table-column label="时间" width="120">
          <template #default="{ row }">
            <span class="mono muted">{{ fmtTime(row.createTime) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作人" width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="mono">{{ row.userId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="类别" width="100">
          <template #default="{ row }">
            <span class="cat">{{ row.bizLabel || row.bizType }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <span class="op" :class="row.operation === 'DELETE' ? 'bad' : 'plain'">
              {{ row.operationLabel || row.operation }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="summary" label="摘要" show-overflow-tooltip />
        <el-table-column label="操作" width="80">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(asRow(row))">详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="changes-pager">
        <el-button size="small" :disabled="offset === 0" @click="go(-1)">上一页</el-button>
        <span class="changes-count mono">
          {{ rows.length ? offset + 1 : 0 }} - {{ offset + rows.length }} / {{ total }}
        </span>
        <el-button size="small" :disabled="offset + rows.length >= total" @click="go(1)">
          下一页
        </el-button>
      </div>
    </div>

    <!-- ── 详情：逐字段差异 ───────────────────────────────────────── -->
      </el-tab-pane>

      <el-tab-pane label="对话审计" name="dialog">
        <DialogAuditPanel />
      </el-tab-pane>
    </el-tabs>

    <el-drawer v-model="detailOpen" size="620px" title="变更详情">
      <template v-if="detail">
        <div class="detail-meta">
          <div class="detail-row">
            <span class="detail-key">时间</span>
            <span class="mono">{{ fmtTime(detail.createTime) }}</span>
          </div>
          <div class="detail-row">
            <span class="detail-key">操作人</span>
            <span class="mono">{{ detail.userId }}</span>
          </div>
          <div class="detail-row">
            <span class="detail-key">对象</span>
            <span class="mono">{{ detail.targetType }} / {{ detail.targetId }}</span>
          </div>
          <div class="detail-row">
            <span class="detail-key">摘要</span>
            <span>{{ detail.summary }}</span>
          </div>
        </div>

        <h4 class="detail-title">字段级差异</h4>
        <div v-if="!diffRows.length" class="empty-state">
          <div class="empty-title">这次变更没有逐字段差异</div>
          <div class="empty-hint">
            早期的记录只留了摘要；站 100 之后的变更会带上 before / after 与逐字段差异。
          </div>
        </div>
        <table v-else class="diff-table">
          <thead>
            <tr>
              <th>字段</th>
              <th>变更前</th>
              <th>变更后</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in diffRows" :key="row.field">
              <td class="diff-field">{{ fieldLabel(row.field) }}</td>
              <td class="diff-old">{{ valueText(row.before) }}</td>
              <td class="diff-new">{{ valueText(row.after) }}</td>
            </tr>
          </tbody>
        </table>
      </template>
    </el-drawer>
  </section>
</template>

<style scoped>
.changes {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.changes-alert {
  margin: 0;
}

.cat {
  font-size: 12px;
  color: var(--ops-slate);
}

.op {
  font-size: 12px;
  font-weight: 600;
}

.op.plain {
  color: var(--ops-brand-ink);
}

.op.bad {
  color: var(--ops-bad);
}

.changes-pager {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-top: 1px solid var(--ops-line-soft);
}

.changes-count {
  color: var(--ops-slate);
  font-size: 12px;
}

.detail-meta {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--ops-line-soft);
}

.detail-row {
  display: flex;
  gap: 12px;
  font-size: 12.5px;
  line-height: 1.7;
}

.detail-key {
  width: 56px;
  flex: 0 0 auto;
  color: var(--ops-faint);
}

.detail-title {
  margin: 16px 0 8px;
  font-size: 13px;
  font-weight: 600;
}

.diff-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.diff-table th {
  text-align: left;
  font-weight: 600;
  color: var(--ops-slate);
  padding: 6px 8px;
  border-bottom: 1px solid var(--ops-line);
}

.diff-table td {
  padding: 8px;
  border-bottom: 1px solid var(--ops-line-soft);
  vertical-align: top;
  line-height: 1.6;
}

.diff-field {
  width: 26%;
  color: var(--ops-ink);
  font-weight: 500;
}

.diff-old {
  color: var(--ops-bad);
  background: var(--ops-bad-soft);
}

.diff-new {
  color: var(--ops-good);
  background: var(--ops-good-soft);
}
</style>
